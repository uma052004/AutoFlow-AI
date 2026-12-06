package ai.autoflow.workflow;

import ai.autoflow.knowledge.KnowledgeService;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static ai.autoflow.workflow.WorkflowContracts.*;

@Component
class WorkflowWorker {
    private static final Logger LOG = LoggerFactory.getLogger(WorkflowWorker.class);
    private static final Set<String> SERVICE_CODES = Set.of("PROVIDER_UNAVAILABLE", "PROVIDER_INVALID_RESPONSE",
        "PROVIDER_CONFIGURATION", "PROVIDER_UNSAFE_DRAFT", "PROVIDER_AUTHENTICATION", "PROVIDER_REQUEST_REJECTED",
        "PROVIDER_RATE_LIMITED", "PROVIDER_TIMEOUT", "PROVIDER_EMPTY_RESPONSE", "PROVIDER_INVALID_JSON",
        "PROVIDER_RESPONSE_STRUCTURE", "PROVIDER_INCOMPLETE_RESPONSE", "PROVIDER_SCHEMA_INVALID",
        "PROVIDER_CITATIONS_INVALID", "PROGRESS_UNAVAILABLE", "WORKFLOW_FAILURE");
    private final WorkflowStore store;
    private final KnowledgeService knowledge;
    private final ObjectMapper mapper;
    private final String token;
    private final URI evaluate;
    private final WorkerActivity.Poll activity;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    WorkflowWorker(WorkflowStore store, KnowledgeService knowledge, ObjectMapper mapper, @Value("${autoflow.ai.token}") String token,
                   @Value("${autoflow.ai.evaluate-url}") URI evaluate, WorkerActivity activity) {
        this.store = store;
        this.knowledge = knowledge;
        this.mapper = mapper;
        this.token = token;
        this.evaluate = evaluate;
        this.activity = activity.newPoll();
    }

    @Scheduled(fixedDelay = 1000)
    void poll() {
        if (token.length() < 32 || !activity.due()) return;
        var claim = store.claim();
        claim.ifPresent(lease -> {
            try {
                process(lease);
            } finally {
                activity.worked();
            }
        });
    }

    private void process(Lease lease) {
        if (lease.exhausted()) {
            store.finish(lease, null, "LEASE_EXPIRED", false);
            return;
        }
        Evaluation input = store.prepare(lease);
        if (input == null) return;
        try {
            input = knowledge.enrich(input);
            var request = HttpRequest.newBuilder(evaluate).timeout(Duration.ofSeconds(46))
                .header("Content-Type", "application/json").header("X-AutoFlow-Token", token)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(input))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode result = mapper.readTree(response.body());
                if (valid(result, input)) store.finish(lease, result, null, false);
                else store.finish(lease, null, "INVALID_WORKFLOW_RESULT", false);
            } else {
                store.finish(lease, null, serviceError(response.body()), response.statusCode() >= 500);
            }
        } catch (org.springframework.web.server.ResponseStatusException error) {
            store.finish(lease, null, "AI_UNREACHABLE", true);
        } catch (IOException error) {
            store.finish(lease, null, "AI_UNREACHABLE", true);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            LOG.info("Workflow worker interrupted. Lease recovery will handle run {}", lease.runId());
        } catch (tools.jackson.core.JacksonException error) {
            store.finish(lease, null, "INVALID_WORKFLOW_RESULT", false);
        }
    }

    private String serviceError(String body) {
        try {
            String code = mapper.readTree(body).path("detail").path("code").asText();
            if (SERVICE_CODES.contains(code)) return code;
        } catch (tools.jackson.core.JacksonException ignored) {
            // Transient HTTP failures may have an empty or non-JSON response.
        }
        return "AI_REQUEST_FAILED";
    }

    static boolean valid(JsonNode result, Evaluation input) {
        if (result == null || !result.isObject() || !Set.of("mock", "llm").contains(result.path("provider").asText())
            || !WorkflowStore.CATEGORIES.contains(result.path("classification").path("category").asText())
            || !result.path("extraction").isObject() || !result.path("routing").isObject()) return false;
        JsonNode verification = result.path("validation");
        String outcome = verification.path("outcome").asText();
        if (!verification.path("requiresHumanApproval").asBoolean() ||
            !Set.of("AWAITING_APPROVAL", "MANUAL_TRIAGE").contains(outcome)) return false;
        var sources = result.path("retrieval").path("sources");
        if (!sources.isArray() || sources.size() > 3) return false;
        Set<String> ids = new HashSet<>();
        String category = result.path("classification").path("category").asText();
        for (var source : sources) {
            String id = source.path("id").asText();
            if (!ids.add(id) || input.policies().stream().noneMatch(policy -> policy.id().toString().equals(id)
                && (policy.ranked() || policy.category().equals(category)) && policy.title().equals(source.path("title").asText())
                && policy.content().equals(source.path("excerpt").asText()))) return false;
        }
        String department = result.path("routing").path("departmentId").asText("");
        if (!department.isEmpty() && input.departments().stream().noneMatch(item ->
            item.id().toString().equals(department) && item.name().equals(result.path("routing").path("department").asText()))) return false;
        JsonNode draft = result.path("response");
        if (draft.isObject()) {
            JsonNode citations = draft.path("citations");
            if (!citations.isArray() || citations.size() != ids.size()
                || draft.path("subject").asText().isBlank() || draft.path("subject").asText().length() > 180
                || draft.path("body").asText().isBlank() || draft.path("body").asText().length() > 2500) return false;
            Set<String> cited = new HashSet<>();
            for (var citation : citations) if (!ids.contains(citation.asText()) || !cited.add(citation.asText())) return false;
        }
        return !"AWAITING_APPROVAL".equals(outcome) || (draft.isObject() && !ids.isEmpty() && !department.isEmpty()
            && !result.path("classification").path("suspiciousInput").asBoolean(true)
            && result.path("extraction").path("missing").isArray() && result.path("extraction").path("missing").isEmpty());
    }
}
