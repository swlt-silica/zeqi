package com.zeqi.application.career;

import com.zeqi.application.scoring.dto.ResumeModels.ParsedResumeDraftDto;
import com.zeqi.application.scoring.service.AiDeepAnalysisService;
import com.zeqi.application.scoring.service.ResumeParserService;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.*;

import static com.zeqi.application.career.CareerModels.*;
import static com.zeqi.application.career.CareerStore.*;
import static com.zeqi.application.career.CareerFactSelectorService.*;

@Service
public class AgentMemoryService {
    private final CareerStore store;
    private final CareerFactSelectorService selector;
    private final ResumeParserService parser;

    public AgentMemoryService(CareerStore store, CareerFactSelectorService selector, ResumeParserService parser) {
        this.store = store;
        this.selector = selector;
        this.parser = parser;
    }

    static String fingerprint(String content) {
        String key = Normalizer.normalize(content, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("[\\p{Z}\\s]+", "");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Entry save(long rev, String id, EntryInput input) {
        return store.write(rev, () -> {
            Entry old = id == null ? null : editable(id);
            if (input == null || input.category() == null) throw new IllegalArgumentException("请选择资料类型");
            if (old != null && old.category() != input.category()) throw new IllegalArgumentException("不能修改已有资料的类别");
            Origin origin = old != null && old.factMeta() != null ? old.factMeta().factOrigin() : Origin.USER_MANUAL;
            String key = persist(old, input, origin, old == null ? "ACTIVE" : old.status());
            return selector.requireEntry(key);
        });
    }

    /** 仅供已获得用户确认的追问流程调用，外部保存请求不能自行指定来源或确认态。 */
    public long workspaceRevision() { return store.revision(); }

    public Entry saveConfirmedAnswer(long rev, EntryInput input) {
        if (input.category() != Category.CAREER_FACT) throw new IllegalArgumentException("请选择职业经历素材");
        return store.write(rev, () -> selector.requireEntry(persist(null, input, Origin.QA_CONFIRMED, "ACTIVE")));
    }

    // 文件无法证明内容由谁确认。跨端导入与本地提取一样，先置于待确认区。
    String importPending(EntryInput input) {
        return persist(null,input,Origin.USER_MANUAL,"PROPOSED");
    }

    public void review(long revision,String id) {
        store.write(revision,()->{
            var item=editable(id);
            if (!"ACTIVE".equals(item.status()) || item.category()==Category.CAREER_FACT || "PERMANENT".equals(item.ttlTier()))
                throw new IllegalArgumentException("只能续期已确认的阶段或短期记忆");
            var time=LocalDateTime.now();
            return store.db.update("UPDATE agent_memory_item SET review_after_at=?,expires_at=?,updated_at=? WHERE id=?",
                    "STAGE".equals(item.ttlTier()) ? time.plusDays(30).toString() : null,
                    "EPHEMERAL".equals(item.ttlTier()) ? time.plusDays(14).toString() : null,time.toString(),id);
        });
    }

    private String persist(Entry old, EntryInput input, Origin origin, String status) {
        Category category = input.category();
        boolean fact = category == Category.CAREER_FACT;
        String title = required(input.title(), 40);
        String content = required(input.content(), 400);
        String fp = fingerprint(content);
        String id = old == null ? UUID.randomUUID().toString() : old.id();
        String tier = fact ? "PERMANENT" : Objects.requireNonNullElse(input.ttlTier(), "STAGE");
        if (!Set.of("PERMANENT","STAGE","EPHEMERAL").contains(tier)) throw new IllegalArgumentException("请选择记忆期限");
        Long track = null;
        FactMeta meta = null;
        if (fact) {
            var scope = Objects.requireNonNullElse(input.reuseScope(), Scope.PERSONAL_ONLY);
            if (scope == Scope.TRACK_ONLY) {
                if (input.trackId() == null || store.tracks().stream().noneMatch(t -> input.trackId().equals(t.id())))
                    throw new IllegalArgumentException("请选择有效的求职方向");
                track = input.trackId();
            }
            String anchor = clean(input.experienceAnchor(), 160);
            String snippet = clean(input.originalSnippet(), 400);
            Long sourceId = input.sourceResumeId();
            String version = null;
            if (sourceId != null) {
                Source source = selector.requireSource(sourceId);
                if (snippet.isEmpty() && anchor.isEmpty()) throw new IllegalArgumentException("请注明母版中的经历名称或原文片段");
                if (!containsEvidence(source, anchor, snippet)) throw new Conflict("母版中未找到这段依据，请核对所属经历和原文");
                version = source.version();
            } else if (!snippet.isBlank() || origin == Origin.RESUME_EXTRACTED) {
                throw new IllegalArgumentException("请保留或选择证据所对应的母版");
            }
            if (origin == Origin.RESUME_EXTRACTED && snippet.isBlank())
                throw new IllegalArgumentException("请保留可核对的原文片段");
            meta = new FactMeta(sourceId, version, anchor, snippet, origin, scope);
        }
        // 同一句话可分别属于两段不同经历。拒绝过的原文不再被自动收集。
        var matches = store.db.queryForList("""
                SELECT status,fact_meta_json FROM agent_memory_item
                WHERE category=? AND content_fingerprint=? AND id<>? AND status<>'SUPERSEDED'
                """, category.name(), fp, id);
        for (var match : matches) {
            boolean rejected = "REJECTED".equals(match.get("status"));
            if (rejected && old == null && "PROPOSED".equals(status)) return null;
            if (rejected) continue;
            if (fact) {
                FactMeta other = store.decode((String) match.get("fact_meta_json"), FactMeta.class);
                if (!Objects.equals(other.sourceResumeId(), meta.sourceResumeId())
                        || !Objects.equals(other.experienceAnchor(), meta.experienceAnchor())) continue;
            }
            if ("PROPOSED".equals(status) && old == null) return null;
            throw new IllegalArgumentException("这条内容已经记录过了");
        }

        LocalDateTime time = LocalDateTime.now();
        boolean sameTier = old != null && old.ttlTier().equals(tier);
        String review = sameTier ? old.reviewAfterAt() : "STAGE".equals(tier) ? time.plusDays(30).toString() : null;
        String expires = sameTier ? old.expiresAt() : "EPHEMERAL".equals(tier) ? time.plusDays(14).toString() : null;
        String metaJson = meta == null ? "{}" : store.encode(meta);
        if (old == null) {
            store.db.update("""
                    INSERT INTO agent_memory_item(id,owner_scope,category,status,ttl_tier,fact_meta_json,track_id,title,
                      content,content_fingerprint,source_type,review_after_at,expires_at,valid_from,created_at,updated_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, id, category.owner(), category.name(), status, tier, metaJson, track, title, content, fp,
                    origin == Origin.AI_PROPOSED ? "CHAT_EXTRACTED" : origin.name(), review, expires,
                    time.toString(), time.toString(), time.toString());
        } else {
            store.db.update("""
                    UPDATE agent_memory_item SET title=?,content=?,content_fingerprint=?,ttl_tier=?,fact_meta_json=?,
                    track_id=?,review_after_at=?,expires_at=?,updated_at=? WHERE id=?
                    """, title, content, fp, tier, metaJson, track, review, expires, time.toString(), id);
        }
        return id;
    }

    private Entry editable(String id) {
        var entry = selector.requireEntry(id);
        if (entry.locked()) throw new Conflict("这条资料已锁定，请先解锁");
        return entry;
    }

    public void toggleLock(long rev, String id) {
        store.write(rev, () -> {
            var entry = selector.requireEntry(id);
            if (!"ACTIVE".equals(entry.status())) throw new IllegalArgumentException("请先确认这条线索");
            return store.db.update("UPDATE agent_memory_item SET locked=1-locked,updated_at=? WHERE id=?", now(), id);
        });
    }

    public void confirm(long rev, String id) {
        store.write(rev, () -> {
            var entry = editable(id);
            if (!"PROPOSED".equals(entry.status())) throw new Conflict("这条线索已处理");
            if (entry.needsRecheck()) throw new Conflict("原始依据已变更，请先编辑核对或忽略这条线索");
            return store.db.update("UPDATE agent_memory_item SET status='ACTIVE',updated_at=? WHERE id=?", now(), id);
        });
    }

    public void reject(long rev, String id) {
        store.write(rev, () -> {
            editable(id);
            CareerSnapshotService.forget(store, id);
            return store.db.update("""
                    UPDATE agent_memory_item SET status='REJECTED',title='',content='',fact_meta_json='{}',
                    evidence_ref_json='[]',rejected_reason_tag='USER_REMOVED',embedding_blob=NULL,track_id=NULL,
                    pinned_core=0,valid_to=?,updated_at=? WHERE id=?
                    """, now(), now(), id);
        });
    }

    public int dismissAllPending(long rev) {
        return store.write(rev, () -> {
            var ids = store.db.queryForList(
                    "SELECT id FROM agent_memory_item WHERE status='PROPOSED' AND locked=0", String.class);
            if (ids.isEmpty()) return 0;
            String at = now();
            for (String id : ids) {
                CareerSnapshotService.forget(store, id);
                store.db.update("""
                        UPDATE agent_memory_item SET status='REJECTED',title='',content='',fact_meta_json='{}',
                        evidence_ref_json='[]',rejected_reason_tag='USER_REMOVED',embedding_blob=NULL,track_id=NULL,
                        pinned_core=0,valid_to=?,updated_at=? WHERE id=?
                        """, at, at, id);
            }
            return ids.size();
        });
    }

    public int extract(long rev, long masterId) {
        return store.write(rev, () -> {
            if (!selector.canExtract(masterId)) throw new IllegalArgumentException("优化稿另存的母版不自动提炼事实，请从原始简历整理或手动确认经历");
            Source source = selector.requireSource(masterId);
            return propose(source, parser.parse(source.text(), false).draft());
        });
    }

    /** M3.5：母版原文已直接作为研判与定制的事实依据，不再在上传/同步时自动切碎成待确认卡片。 */
    public void onMasterParsed(long masterId, ParsedResumeDraftDto draft) {
        // intentionally no-op: keep original master intact without generating fragmented PROPOSED cards
    }

    private int propose(Source source, ParsedResumeDraftDto draft) {
        if (source.text().isBlank() || draft == null) return 0;
        int added = 0;
        boolean hasEvidence = false;
        if (draft.getProjects() != null) for (var p : draft.getProjects()) {
            if (p == null || p.getName() == null || p.getName().isBlank() || p.getHighlights() == null
                    || AiDeepAnalysisService.isLegacyBlankTemplateProject(p)) continue;
            String anchor = locateExperience(source, p.getName(), p.getRole(), p.getPeriod());
            if (anchor == null) continue;
            for (String text : p.getHighlights()) {
                if (text == null || text.isBlank() || text.length() > 400
                        || !containsEvidence(source, anchor, text.strip())) continue;
                hasEvidence = true;
                if (proposeLine(source, anchor, text.strip())) added++;
            }
        }
        // 非结构化简历只收集有明确列表符号的原句，交给本人核对，不猜测公司名。
        if (!hasEvidence && (draft.getProjects() == null || draft.getProjects().isEmpty())) {
            for (String line : source.text().lines().map(String::strip).toList()) {
                if (line.length() < 10 || line.length() > 402 || line.contains("**")
                        || !(line.startsWith("- ") || line.startsWith("• ") || line.startsWith("* "))) continue;
                if (proposeLine(source, "", line.substring(2).strip())) added++;
                if (added >= 12) break;
            }
        }
        return added;
    }

    private boolean proposeLine(Source source, String anchor, String text) {
        if (text.isBlank() || text.length() > 400) return false;
        String title = anchor.isBlank() ? "简历中的经历"
                : anchor.substring(0, anchor.offsetByCodePoints(0, Math.min(40, anchor.codePointCount(0, anchor.length()))));
        var input = new EntryInput(Category.CAREER_FACT, title, text, "PERMANENT",
                null, Scope.ALL_RELATED, source.id(), anchor, text);
        return persist(null, input, Origin.RESUME_EXTRACTED, "PROPOSED") != null;
    }
}
