package ai.autoflow.knowledge;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ai.autoflow.workflow.WorkflowContracts.Evaluation;
import ai.autoflow.workflow.WorkflowContracts.Policy;
import ai.autoflow.workflow.WorkerActivity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class KnowledgeService {
    private final KnowledgeStore store;
    private final KnowledgeClient client;
    private final int top;
    private final double threshold;
    private final WorkerActivity.Poll activity;

    KnowledgeService(KnowledgeStore store, KnowledgeClient client,
                     @Value("${autoflow.knowledge.top-k}") int top,
                     @Value("${autoflow.knowledge.threshold}") double threshold, WorkerActivity activity) {
        this.store=store;
        this.client=client;
        if (top<1 || top>3 || !Double.isFinite(threshold) || threshold<0.1 || threshold>1) {
            throw new IllegalArgumentException("Invalid knowledge retrieval settings.");
        }
        this.top=top;
        this.threshold=threshold;
        this.activity=activity.newPoll();
    }

    @Scheduled(fixedDelay=1200)
    void poll() {
        if (!activity.due()) return;
        var claim=store.claim();
        if (claim.isEmpty()) return;
        activity.worked();
        var lease=claim.get();
        var job=store.read(lease);
        if (job==null) return;
        if (lease.exhausted()) {
            store.complete(lease,job,null,"LEASE_EXPIRED",false);
            return;
        }
        try {
            var result=client.call("index",Map.of("format",job.format(),
                "data",Base64.getEncoder().encodeToString(job.source()),"size",job.chunkSize(),"overlap",job.overlap()));
            store.complete(lease,job,result,null,false);
        } catch (KnowledgeClient.Failure failure) {
            store.complete(lease,job,null,failure.getMessage(),failure.retryable);
        }
    }

    record Search(String text, Integer topK, Double threshold) {}
    record SearchResult(String profile, List<KnowledgeStore.Hit> hits) {}

    SearchResult search(String email, UUID org, Search input) {
        store.authorize(email,org);
        String text=input.text();
        int count=input.topK()==null ? top : input.topK();
        double minimum=input.threshold()==null ? threshold : input.threshold();
        if (text==null || text.isBlank() || text.length()>3000 || text.indexOf(0)>=0 ||
            count<1 || count>10 || !Double.isFinite(minimum) || minimum<0.1 || minimum>1) {
            throw KnowledgeStore.bad("Use a query up to 3000 characters, 1–10 hits and a threshold from 0.1 to 1.");
        }
        return retrieve(org,text,count,minimum);
    }

    private SearchResult retrieve(UUID org,String text,int count,double minimum) {
        try {
            var result=client.call("embed",Map.of("text",text));
            String profile=KnowledgeClient.profile(result);
            return new SearchResult(profile,store.search(org,text,profile,KnowledgeClient.vector(result.path("embedding")),minimum,count));
        } catch (KnowledgeClient.Failure error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Embedding service unavailable.");
        }
    }

    public Evaluation enrich(Evaluation input) {
        if (!store.hasReady(input.organizationId())) return input;
        String query=input.subject()+" "+input.message();
        var hits=retrieve(input.organizationId(),query.substring(0,Math.min(query.length(),3000)),top,threshold).hits();
        if (hits.isEmpty()) return input;
        var ranked=hits.stream().map(hit -> new Policy(hit.chunkId(),
            hit.title().substring(0,Math.min(hit.title().length(),160))+" · chunk "+hit.ordinal(),
            hit.category(),hit.content(),true)).toList();
        return new Evaluation(input.organizationId(),input.runId(),input.lease(),input.attempt(),input.subject(),input.message(),
            input.customerName(),input.customerEmail(),ranked,input.departments());
    }
}
