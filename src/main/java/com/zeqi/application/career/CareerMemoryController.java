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
        return store.read(() -> new Workspace(store.revision(), CareerStore.now(), dossiers.current(), dossiers.history(),
                store.tracks(), selector.masters(), selector.entries(), snapshots.list()));
    }

    @PutMapping("/dossier")
    public Dossier save(@RequestParam long revision, @RequestBody Profile profile) {
        return dossiers.save(revision, profile);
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
