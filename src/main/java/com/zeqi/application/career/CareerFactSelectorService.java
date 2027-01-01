package com.zeqi.application.career;

import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

import static com.zeqi.application.career.CareerModels.*;
import static com.zeqi.application.career.CareerStore.now;

/** 本地判定复用资格。只比较原有证据，不能用「母版中没有用户补充的话」判断冲突。 */
@Service
public class CareerFactSelectorService {
    private final CareerStore store;

    public CareerFactSelectorService(CareerStore store) {
        this.store = store;
    }

    record Source(long id, String version, String text) {}

    List<Master> masters() {
        return store.db.query("""
                SELECT id,title,updated_at FROM user_resume
                WHERE coalesce(resume_kind,'MASTER')='MASTER' AND coalesce(generated_origin,'')<>'AI_OPTIMIZED'
                ORDER BY updated_at DESC,id DESC
                """, (r, i) -> new Master(r.getLong(1), r.getString(2), r.getString(3)));
    }

    boolean canExtract(long id) {
        return store.db.queryForObject("""
                SELECT count(*) FROM user_resume WHERE id=? AND coalesce(resume_kind,'MASTER')='MASTER'
                AND coalesce(generated_origin,'')<>'AI_OPTIMIZED'
                """, Integer.class, id) == 1;
    }

    Source source(long id) {
        return store.db.query("""
                SELECT id,updated_at,coalesce(structured_markdown,sanitized_text,'') FROM user_resume
                WHERE id=? AND coalesce(resume_kind,'MASTER')='MASTER'
                """, (r, i) -> new Source(r.getLong(1), r.getString(2), r.getString(3)), id)
                .stream().findFirst().orElse(null);
    }

    Source requireSource(long id) {
        Source s = source(id);
        if (s == null) throw new IllegalArgumentException("来源母版不存在，请重新选择");
        return s;
    }

    // 已有三级标题保留整段抬头，防止同公司两段晋升共用一个公司名锚点。
    static String locateExperience(Source source, String name, String role, String period) {
        String match = null;
        for (String line : source.text().lines().toList()) {
            String t = line.strip();
            if (!t.startsWith("### ") || !t.contains(name)) continue;
            if (role != null && !role.isBlank() && !t.contains(role)) continue;
            if (period != null && !period.isBlank() && !t.contains(period)) continue;
            if (match != null) return null;
            match = t.substring(4).strip();
        }
        if (match != null && match.length() <= 160) return match;
        return name.length() <= 160 ? name : null;
    }

    // 精确检查所属经历和证据，两者之间出现新标题即结束匹配。
    public boolean hasSourceEvidence(long id, String anchor, String snippet) {
        return containsEvidence(source(id), anchor, snippet);
    }

    static boolean containsEvidence(Source source, String anchor, String snippet) {
        if (source == null) return false;
        String text = normalizeLines(source.text());
        anchor = normalizeLines(anchor);
        snippet = normalizeLines(snippet);
        if (anchor.isBlank()) return snippet.isBlank() || text.contains(snippet);
        // 同一家公司可能先出现在个人概要，再出现在经历标题中，逐个检查各自所在的块。
        for (int at = text.indexOf(anchor); at >= 0; at = text.indexOf(anchor, at + anchor.length())) {
            if (snippet.isBlank()) return true;
            int start = text.lastIndexOf('\n', at - 1) + 1;
            int evidence = text.indexOf(snippet, start);
            if (evidence < 0) return false;
            if (text.substring(start, evidence + snippet.length()).lines().skip(1)
                    .noneMatch(line -> line.stripLeading().startsWith("#"))) return true;
        }
        return false;
    }

    private static String normalizeLines(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private Entry row(ResultSet r, Map<Long, Optional<Source>> cache) throws SQLException {
        Category category = Category.valueOf(r.getString("category"));
        FactMeta meta = category == Category.CAREER_FACT ? store.decode(r.getString("fact_meta_json"), FactMeta.class) : null;
        boolean stale = false;
        if (meta != null && meta.sourceResumeId() != null) {
            var src = cache.computeIfAbsent(meta.sourceResumeId(), id -> Optional.ofNullable(source(id))).orElse(null);
            stale = !containsEvidence(src, meta.experienceAnchor(), meta.originalSnippet());
        }
        return new Entry(r.getString("id"), r.getString("owner_scope"), category, r.getString("status"),
                r.getString("ttl_tier"), r.getObject("track_id") == null ? null : r.getLong("track_id"),
                r.getString("title"), r.getString("content"), meta, r.getString("source_type"),
                r.getBoolean("locked"), r.getString("updated_at"), r.getString("review_after_at"),
                r.getString("expires_at"), stale);
    }

    List<Entry> entries() {
        var cache = new HashMap<Long, Optional<Source>>();
        return store.db.query("""
                SELECT * FROM agent_memory_item WHERE status IN ('ACTIVE','PROPOSED')
                ORDER BY updated_at DESC,id
                """, (r, i) -> row(r, cache));
    }

    Entry requireEntry(String id) {
        return store.db.query("SELECT * FROM agent_memory_item WHERE id=? AND status IN ('ACTIVE','PROPOSED')",
                (r, i) -> row(r, new HashMap<>()), id).stream().findFirst()
                .orElseThrow(() -> new Conflict("该条资料已变更，请刷新"));
    }

    /** M2 在此结果上做岗位相关性排序和语义检查。复核列表只供核对，不参与自动引用。 */
    public Selection select(Long trackId) {
        return store.read(() -> {
            String time = now();
            var cache = new HashMap<Long, Optional<Source>>();
            var rows = store.db.query("""
                    SELECT * FROM agent_memory_item WHERE category='CAREER_FACT' AND owner_scope='USER'
                    AND status='ACTIVE' AND valid_from<=? AND (valid_to IS NULL OR valid_to>?)
                    AND (track_id IS NULL OR (track_id=? AND EXISTS(SELECT 1 FROM job_track t WHERE t.id=track_id)))
                    ORDER BY importance DESC,updated_at DESC
                    """, (r, i) -> row(r, cache), time, time, trackId);
            List<Entry> usable = new ArrayList<>();
            List<Entry> pending = new ArrayList<>();
            for (Entry e : rows) {
                Scope scope = e.factMeta().reuseScope();
                if (scope != Scope.ALL_RELATED && !(scope == Scope.TRACK_ONLY && trackId != null && trackId.equals(e.trackId()))) continue;
                (e.needsRecheck() ? pending : usable).add(e);
            }
            return new Selection(usable, pending);
        });
    }
}
