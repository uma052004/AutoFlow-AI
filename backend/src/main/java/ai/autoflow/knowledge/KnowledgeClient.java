package ai.autoflow.knowledge;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class KnowledgeClient {
    private static final Pattern PROFILE = Pattern.compile("mock-hash-384-v1|remote-384-[a-f0-9]{24}");
    private final ObjectMapper mapper;
    private final URI base;
    private final String token;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    KnowledgeClient(ObjectMapper mapper, @Value("${autoflow.ai.evaluate-url}") URI evaluate,
                    @Value("${autoflow.ai.token}") String token) {
        this.mapper = mapper;
        this.base = evaluate.resolve("/internal/v1/knowledge/");
        this.token = token;
    }

    JsonNode call(String operation, Map<String, ?> payload) {
        try {
            var request = HttpRequest.newBuilder(base.resolve(operation)).timeout(Duration.ofSeconds(operation.equals("embed") ? 15 : 54))
                .header("Content-Type", "application/json").header("X-AutoFlow-Token", token)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload))).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            var result = mapper.readTree(response.body());
            if (response.statusCode() != 200) {
                String code = result.path("detail").path("code").asText();
                throw new Failure(code.matches("[A-Z_]{1,60}") ? code : "KNOWLEDGE_SERVICE_ERROR",
                    response.statusCode() >= 500);
            }
            return result;
        } catch (IOException error) {
            throw new Failure("KNOWLEDGE_SERVICE_UNAVAILABLE", true);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new Failure("KNOWLEDGE_SERVICE_INTERRUPTED", true);
        } catch (tools.jackson.core.JacksonException error) {
            throw new Failure("INVALID_KNOWLEDGE_RESPONSE", false);
        }
    }

    static String profile(JsonNode result) {
        String value = result.path("profile").asText();
        if (!PROFILE.matcher(value).matches()) throw new Failure("INVALID_EMBEDDING_PROFILE", false);
        return value;
    }

    static String vector(JsonNode values) {
        if (!values.isArray() || values.size() != 384) throw new Failure("INVALID_EMBEDDING", false);
        var result = new java.util.StringJoiner(",", "[", "]");
        boolean nonzero = false;
        for (var item : values) {
            float number = item.floatValue();
            if (!item.isNumber() || !Float.isFinite(number)) throw new Failure("INVALID_EMBEDDING", false);
            nonzero |= number != 0;
            result.add(Float.toString(number));
        }
        if (!nonzero) throw new Failure("INVALID_EMBEDDING", false);
        return result.toString();
    }

    static class Failure extends RuntimeException {
        final boolean retryable;
        Failure(String code, boolean retryable) { super(code); this.retryable = retryable; }
    }
}
