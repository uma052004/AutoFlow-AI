package ai.autoflow.workflow;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@RestController
class InternalWorkflowController {
    private final WorkflowStore workflows;
    private final ObjectMapper mapper;
    private final byte[] token;

    InternalWorkflowController(WorkflowStore workflows, ObjectMapper mapper, @Value("${autoflow.ai.token}") String token) {
        this.workflows = workflows;
        this.mapper = mapper;
        this.token = token.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/internal/v1/workflow-progress")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void progress(@RequestHeader(value = "X-AutoFlow-Token", defaultValue = "") String supplied,
                  @RequestBody(required = false) byte[] body) {
        if (token.length < 32 || !MessageDigest.isEqual(token, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Service authentication required.");
        }
        if (body == null || body.length > 22000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid workflow progress.");
        }
        WorkflowContracts.Progress progress;
        try {
            progress = mapper.readValue(body, WorkflowContracts.Progress.class);
        } catch (JacksonException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid workflow progress.");
        }
        if (progress == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid workflow progress.");
        workflows.progress(progress);
    }
}
