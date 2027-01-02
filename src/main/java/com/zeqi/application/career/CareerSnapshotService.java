package com.zeqi.application.career;

import org.springframework.stereotype.Service;

import java.util.*;

import static com.zeqi.application.career.CareerModels.*;
import static com.zeqi.application.career.CareerStore.now;

/** 只还原档案与记忆，不触碰招聘平台、求职岗位配置、原件和凭证。 */
@Service
public class CareerSnapshotService {
    private static final List<String> COLUMNS = List.of("id","owner_scope","category","status","ttl_tier",
            "fact_meta_json","track_id","title","content","content_fingerprint","rejected_reason_tag","confidence",
            "importance","pinned_core","locked","source_type","source_event_id","evidence_ref_json","review_after_at",
            "expires_at","batch_id","is_new_unreviewed","valid_from","valid_to","superseded_by_id","created_at","updated_at");
    private static final String FIELDS = String.join(",", COLUMNS);
    private static final String RESTORE_ROW = "INSERT INTO agent_memory_item(" + FIELDS + ") VALUES ("
            + String.join(",", Collections.nCopies(COLUMNS.size(), "?")) + ")";
    private record Backup(int formatVersion, Dossier dossier, List<Map<String,Object>> items) {}

    private final CareerStore store;
    private final CareerDossierService dossiers;

    public CareerSnapshotService(CareerStore store, CareerDossierService dossiers) {
        this.store = store;
        this.dossiers = dossiers;
    }

    List<Snapshot> list() {
        return store.db.query("""
                SELECT id,trigger_type,summary,item_count,created_at FROM agent_memory_snapshot ORDER BY created_at DESC,rowid DESC
                """, (r, i) -> new Snapshot(r.getString(1),r.getString(2),r.getString(3),r.getInt(4),r.getString(5)));
    }

    public String create(long rev) {
        return store.write(rev, () -> capture("MANUAL_BACKUP", "手动保存"));
    }

    String capture(String type, String summary) {
        var items = store.db.queryForList("SELECT " + FIELDS + " FROM agent_memory_item WHERE status <> 'REJECTED'");
        var backup=new Backup(1,dossiers.current(),items);
        if (CareerPrivacy.sensitive(store.json.valueToTree(backup)))
            throw new IllegalArgumentException("资料中可能包含凭证或本机路径，请移除后再备份");
        String id = UUID.randomUUID().toString();
        store.db.update("""
                INSERT INTO agent_memory_snapshot(id,trigger_type,summary,snapshot_json,item_count,created_at)
                VALUES (?,?,?,?,?,?)
                """, id, type, summary, store.encode(backup), items.size(), now());
        store.db.update("""
                DELETE FROM agent_memory_snapshot WHERE id IN (
                    SELECT id FROM agent_memory_snapshot WHERE trigger_type <> 'MANUAL_BACKUP'
                    ORDER BY created_at DESC,rowid DESC LIMIT -1 OFFSET 20
                )
                """);
        return id;
    }

    /** 删除或拒绝时连同旧快照中的该条记录一起清除，只在主表留下拒绝指纹。 */
    static void forget(CareerStore store, String id) {
        var rows = store.db.queryForList("""
                SELECT id,snapshot_json FROM agent_memory_snapshot
                WHERE format_version=1 AND instr(snapshot_json,?)>0
                """, id);
        for (var row : rows) {
            Backup saved = store.decode((String) row.get("snapshot_json"), Backup.class);
            var remaining = saved.items().stream().filter(m -> !id.equals(m.get("id"))).toList();
            if (remaining.size() == saved.items().size()) continue;
            store.db.update("UPDATE agent_memory_snapshot SET item_count=?,snapshot_json=? WHERE id=?",
                    remaining.size(), store.encode(new Backup(1, saved.dossier(), remaining)), row.get("id"));
        }
    }

    public void delete(long rev, String id) {
        store.write(rev, () -> store.db.update("DELETE FROM agent_memory_snapshot WHERE id=?", id));
    }

    public void restore(long rev, String id) {
        store.write(rev, () -> {
            String text = store.db.query("SELECT snapshot_json FROM agent_memory_snapshot WHERE id=? AND format_version=1",
                    (r, i) -> r.getString(1), id).stream().findFirst()
                    .orElseThrow(() -> new Conflict("快照不存在或版本不兼容"));
            Backup snapshot = store.decode(text, Backup.class);
            if (snapshot.formatVersion() != 1 || snapshot.items() == null) throw new Conflict("无法读取这个快照");
            capture("AUTO_PRE_ROLLBACK", "恢复前自动保存");
            dossiers.restoreSnapshot(snapshot.dossier());
            // 同一句话可以属于不同任职经历。锁定及拒绝按素材的稳定 ID 保护。
            var ids = new HashSet<>(store.db.queryForList(
                    "SELECT id FROM agent_memory_item WHERE locked=1 OR status='REJECTED'", String.class));
            store.db.update("DELETE FROM agent_memory_item WHERE locked=0 AND status<>'REJECTED'");
            for (var row : snapshot.items()) {
                if (ids.contains(row.get("id"))) continue;
                store.db.update(RESTORE_ROW, COLUMNS.stream().map(row::get).toArray());
            }
            return null;
        });
    }
}
