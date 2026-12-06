package ai.autoflow.knowledge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/orgs/{orgId}/knowledge")
class KnowledgeController {
    private final KnowledgeStore store;
    private final KnowledgeService service;

    KnowledgeController(KnowledgeStore store, KnowledgeService service) {
        this.store=store;
        this.service=service;
    }

    @GetMapping("/documents")
    List<KnowledgeStore.Document> list(Principal user,@PathVariable UUID orgId,
            @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="") String category,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String kind) {
        return store.list(user.getName(),orgId,q,category,status,kind);
    }

    @GetMapping("/documents/{id}")
    KnowledgeStore.Preview detail(Principal user,@PathVariable UUID orgId,@PathVariable UUID id) {
        return store.detail(user.getName(),orgId,id);
    }

    @PostMapping("/documents")
    @ResponseStatus(HttpStatus.ACCEPTED)
    KnowledgeStore.Preview create(Principal user,@PathVariable UUID orgId,@RequestBody KnowledgeStore.Edit input) {
        if (input.text()==null) throw KnowledgeStore.bad("Enter document text.");
        return store.create(user.getName(),orgId,input,"Manual entry","txt",input.text().getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping(value="/documents/upload",consumes="multipart/form-data")
    @ResponseStatus(HttpStatus.ACCEPTED)
    KnowledgeStore.Preview upload(Principal user,@PathVariable UUID orgId,@RequestParam MultipartFile file,
            @RequestParam String title,@RequestParam String category,@RequestParam String kind,
            @RequestParam int chunkSize,@RequestParam int overlap) throws IOException {
        String original=file.getOriginalFilename();
        if (original==null || original.length()>180 || original.chars().anyMatch(c -> c<32 || c==47 || c==92)) {
            throw KnowledgeStore.bad("Use a valid filename.");
        }
        int dot=original.lastIndexOf('.');
        String format=dot<0 ? "" : original.substring(dot+1).toLowerCase(Locale.ROOT);
        if (format.equals("markdown")) format="md";
        return store.create(user.getName(),orgId,new KnowledgeStore.Edit(title,category,kind,null,chunkSize,overlap),
            original,format,file.getBytes());
    }

    @PatchMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    KnowledgeStore.Preview edit(Principal user,@PathVariable UUID orgId,@PathVariable UUID id,@RequestBody KnowledgeStore.Edit input) {
        return store.edit(user.getName(),orgId,id,input);
    }

    @PostMapping("/documents/{id}/reprocess")
    @ResponseStatus(HttpStatus.ACCEPTED)
    KnowledgeStore.Preview reprocess(Principal user,@PathVariable UUID orgId,@PathVariable UUID id) {
        return store.reprocess(user.getName(),orgId,id);
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal user,@PathVariable UUID orgId,@PathVariable UUID id) {
        store.delete(user.getName(),orgId,id);
    }

    @PostMapping("/search")
    KnowledgeService.SearchResult search(Principal user,@PathVariable UUID orgId,@RequestBody KnowledgeService.Search input) {
        return service.search(user.getName(),orgId,input);
    }
}
