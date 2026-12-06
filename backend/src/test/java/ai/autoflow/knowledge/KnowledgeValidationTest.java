package ai.autoflow.knowledge;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeValidationTest {
    @Test
    void checksFileSignatureEncodingAndType() {
        KnowledgeStore.validateFile("md", "# Refund policy".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThrows(ResponseStatusException.class, () -> KnowledgeStore.validateFile("pdf", new byte[]{1,2,3}));
        assertThrows(ResponseStatusException.class, () -> KnowledgeStore.validateFile("exe", new byte[]{1}));
        assertThrows(ResponseStatusException.class, () -> KnowledgeStore.validateFile("txt", new byte[]{0}));
        assertThrows(ResponseStatusException.class, () -> KnowledgeStore.validateFile("txt", new byte[2_000_001]));
    }

    @Test
    void checksChunkOverlapAndVectorDimension() {
        assertThrows(ResponseStatusException.class, () -> KnowledgeStore.check(
            new KnowledgeStore.Edit("Policy","GENERAL","POLICY",null,200,200)));
        assertThrows(KnowledgeClient.Failure.class, () -> KnowledgeClient.vector(JsonMapper.builder().build().readTree("[0,1]")));
    }
}
