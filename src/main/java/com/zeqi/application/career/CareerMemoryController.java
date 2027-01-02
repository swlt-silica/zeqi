package com.zeqi.application.career;

import com.zeqi.application.security.AuthLockService;
import com.zeqi.application.security.LocalAccessGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static com.zeqi.application.career.CareerModels.*;

@RestController
@RequestMapping("/api/career")
@RequiredArgsConstructor
public class CareerMemoryController {
    private final CareerStore store;
    private final CareerDossierService dossiers;
    private final AgentMemoryService memory;
    private final CareerFactSelectorService selector;
    private final CareerSnapshotService snapshots;
    private final CareerFeedbackService feedback;
    private final CareerTransferService transfer;

    @ModelAttribute
    void protect(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        LocalAccessGuard.requireLocalAccess(request, "请在本机或已解锁的会话中管理职业资料");
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())
                && !AuthLockService.CSRF_HEADER_VALUE.equals(request.getHeader(AuthLockService.CSRF_HEADER_NAME))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "请通过择栖页面操作");
        }
    }

    @GetMapping
    public Workspace workspace() {
        return store.read(() -> {
            var entries=selector.entries();
            return new Workspace(store.revision(),CareerStore.now(),dossiers.current(),dossiers.history(),
                    store.tracks(),selector.masters(),entries,snapshots.list(),feedback.health(entries),
                    dossiers.isAiConfigured());
        });
    }

    @PostMapping("/memory/search")
    public Map<String,java.util.List<String>> search(@RequestBody Map<String,String> body) {
        return Map.of("ids",feedback.search(body.get("query")));
    }

    @PostMapping("/memory/rebuild")
    public void rebuild(@RequestParam long revision) {
        feedback.rebuildFtsIndex(revision);
    }

    @PostMapping("/memory/{id}/review")
    public void review(@RequestParam long revision,@PathVariable String id) {
        memory.review(revision,id);
    }

    @PostMapping("/transfer/export")
    public ResponseEntity<byte[]> export(@RequestParam long revision,@RequestParam String format) {
        var data=transfer.export(revision,format);
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=\"zeqi-career."+format+"\"")
                .contentType(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM).body(data);
    }

    @PostMapping("/transfer/import")
    public CareerTransferService.Result importData(@RequestParam long revision,@RequestParam String format,
            @RequestParam CareerTransferService.Mode mode,HttpServletRequest request) throws java.io.IOException {
        if (request.getContentLengthLong()>CareerTransferService.MAX_BYTES)
            throw new IllegalArgumentException("资料文件不能超过 1 MB");
        return transfer.apply(revision,mode,format,request.getInputStream().readNBytes(CareerTransferService.MAX_BYTES+1));
    }

    @PutMapping("/dossier")
    public Dossier save(@RequestParam long revision, @RequestBody Profile profile) {
        return dossiers.save(revision, profile);
    }

    @PostMapping("/dossier/ai-draft")
    public AiProfileDraft generateAiDraft(@RequestBody(required = false) Map<String, Object> body) {
        Long masterId = null;
        if (body != null && body.get("masterId") instanceof Number n && n.longValue() > 0) {
            masterId = n.longValue();
        }
        return dossiers.generateAiDraft(masterId);
    }

    @PostMapping("/dossier/lock/{section}")
    public Dossier lock(@RequestParam long revision, @PathVariable String section) {
        return dossiers.toggleLock(revision, section);
    }

    @PostMapping("/dossier/restore/{version}")
    public Dossier restoreVersion(@RequestParam long revision, @PathVariable long version) {
        return dossiers.restoreVersion(revision, version);
    }

    @PostMapping("/dossier/tracks/{index}")
    public Dossier derive(@RequestParam long revision, @PathVariable int index) {
        return dossiers.derive(revision, index);
    }

    @PostMapping("/memory")
    public Entry create(@RequestParam long revision, @RequestBody EntryInput body) {
        return memory.save(revision, null, body);
    }

    @PutMapping("/memory/{id}")
    public Entry edit(@RequestParam long revision, @PathVariable String id, @RequestBody EntryInput body) {
        return memory.save(revision, id, body);
    }

    @PostMapping("/memory/{id}/confirm")
    public void confirm(@RequestParam long revision, @PathVariable String id) {
        memory.confirm(revision, id);
    }

    @PostMapping("/memory/{id}/lock")
    public void toggleLock(@RequestParam long revision, @PathVariable String id) {
        memory.toggleLock(revision, id);
    }

    @DeleteMapping("/memory/{id}")
    public void reject(@RequestParam long revision, @PathVariable String id) {
        memory.reject(revision, id);
    }

    @PostMapping("/memory/pending/dismiss-all")
    public Map<String, Integer> dismissAllPending(@RequestParam long revision) {
        return Map.of("dismissed", memory.dismissAllPending(revision));
    }

    @PostMapping("/extract/{masterId}")
    public Map<String, Integer> extract(@RequestParam long revision, @PathVariable long masterId) {
        return Map.of("added", memory.extract(revision, masterId));
    }

    @PostMapping("/snapshots")
    public Map<String, String> snapshot(@RequestParam long revision) {
        return Map.of("id", snapshots.create(revision));
    }

    @PostMapping("/snapshots/{id}/restore")
    public void restore(@RequestParam long revision, @PathVariable String id) {
        snapshots.restore(revision, id);
    }

    @DeleteMapping("/snapshots/{id}")
    public void delete(@RequestParam long revision, @PathVariable String id) {
        snapshots.delete(revision, id);
    }

    @ExceptionHandler({IllegalArgumentException.class, Conflict.class})
    public ResponseEntity<Map<String,String>> error(RuntimeException e) {
        return ResponseEntity.status(e instanceof Conflict ? 409 : 400).body(Map.of("message", e.getMessage()));
    }
}
