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
                SELECT id,title,updated_at,coalesce(is_active,0),summary_text,parsed_profile_json,
                       role_tags_json,structured_markdown,sanitized_text
                FROM user_resume
                WHERE coalesce(resume_kind,'MASTER')='MASTER' AND coalesce(generated_origin,'')<>'AI_OPTIMIZED'
                ORDER BY coalesce(is_active,0) DESC,updated_at DESC,id DESC
                """, (r, i) -> buildMasterPreview(
                r.getLong(1), r.getString(2), r.getString(3), r.getInt(4) == 1,
                r.getString(5), r.getString(6), r.getString(7), r.getString(8), r.getString(9)));
    }

    private Master buildMasterPreview(long id, String title, String updatedAt, boolean active,
                                      String summaryCol, String parsedJson, String roleTagsJson,
                                      String structuredMd, String sanitizedText) {
        String draftSummary = "";
        List<String> skills = new ArrayList<>();
        List<String> roles = new ArrayList<>(store.stringList(roleTagsJson));
        Integer years = null;
        String degree = "";
        String city = "";
        if (parsedJson != null && !parsedJson.isBlank()) {
            try {
                var root = store.json.readTree(parsedJson);
                var draft = root.has("draft") && root.get("draft").isObject() ? root.get("draft") : root;
                draftSummary = CareerPrivacy.field(draft.path("summaryText").asText(""));
                degree = CareerPrivacy.field(draft.path("userDegree").asText(""));
                city = CareerPrivacy.field(draft.path("homeCity").asText(""));
                if (draft.path("yearsOfExperience").isNumber()) {
                    int y = draft.path("yearsOfExperience").asInt(-1);
                    if (y >= 0 && y <= 60) years = y;
                }
                appendSafeStrings(skills, draft.path("coreSkills"), 10);
                if (skills.size() < 6) appendSafeStrings(skills, draft.path("bonusSkills"), 10);
                if (roles.isEmpty()) appendSafeStrings(roles, draft.path("suggestedTargetRoles"), 4);
            } catch (Exception ignored) {
                // 解析预览仅用于轻量展示，旧数据格式异常时优雅降级。
            }
        }
        String summary = cleanPreviewProse(extractSummarySection(structuredMd));
        if (summary.isBlank()) summary = cleanPreviewProse(draftSummary);
        if (summary.isBlank()) summary = cleanPreviewProse(summaryCol);
        if (summary.isBlank()) summary = cleanPreviewProse(fallbackSummary(structuredMd, sanitizedText));
        if (summary.codePointCount(0, summary.length()) > 240) {
            summary = summary.substring(0, summary.offsetByCodePoints(0, 239)) + "…";
        }
        var cleanRoles = roles.stream().map(CareerPrivacy::field).filter(s -> !s.isBlank()).distinct().limit(4).toList();
        return new Master(id, title, updatedAt, active, summary, List.copyOf(skills), cleanRoles, years, degree, city);
    }

    private static String extractSummarySection(String structuredMd) {
        if (structuredMd == null || structuredMd.isBlank()) return "";
        boolean inSummary = false;
        var out = new ArrayList<String>();
        for (String line : structuredMd.lines().toList()) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            if (t.startsWith("#")) {
                if (inSummary && !out.isEmpty()) break;
                String h = t.replaceFirst("^#+\\s*", "").strip();
                inSummary = h.contains("简介") || h.contains("优势") || h.contains("概要") || h.contains("总结") || h.equalsIgnoreCase("Summary");
                continue;
            }
            if (!inSummary || t.startsWith(">") || t.startsWith("---") || t.startsWith("|")) continue;
            String plain = t.replaceFirst("^[-*•]\\s+", "").strip();
            if (!plain.isEmpty()) out.add(plain);
            if (out.size() >= 3) break;
        }
        return CareerPrivacy.field(String.join(" ", out));
    }

    private static String cleanPreviewProse(String raw) {
        String s = CareerPrivacy.field(raw);
        if (s.isBlank()) return "";
        int mdCut = s.indexOf("# ");
        int mdCut2 = s.indexOf("## ");
        int cut = mdCut >= 0 && mdCut2 >= 0 ? Math.min(mdCut, mdCut2) : Math.max(mdCut, mdCut2);
        if (cut > 0) s = s.substring(0, cut).strip();
        else if (cut == 0) return "";
        // 本地界面预览不露出给大模型用的脱敏占位尾缀（如“联系电话：[已脱敏手机号]; 电子邮箱：[已脱敏邮箱]”）。
        s = s.replaceAll("(?:[;；。,.，\\s])*(?:联系(?:电话|方式)|手机(?:号码?)?|电话|电子?邮箱|微信号?|QQ号?|通讯地址)\\s*[:：]?\\s*\\[已脱敏[^\\]]*\\][;；。,.，\\s]*", " ");
        s = s.replaceAll("\\[已脱敏[^\\]]*\\]", "");
        return s.replaceAll("\\s+", " ").replaceAll("[;；、,，]+$", "").strip();
    }

    private static void appendSafeStrings(List<String> target, com.fasterxml.jackson.databind.JsonNode arr, int max) {
        if (arr == null || !arr.isArray()) return;
        for (var n : arr) {
            if (target.size() >= max) break;
            if (n != null && n.isTextual()) {
                String v = CareerPrivacy.field(n.asText(""));
                if (!v.isBlank() && v.length() <= 32 && !target.contains(v)) target.add(v);
            }
        }
    }

    private static String fallbackSummary(String structuredMd, String sanitizedText) {
        String raw = structuredMd != null && !structuredMd.isBlank() ? structuredMd : Objects.toString(sanitizedText, "");
        if (raw.isBlank()) return "";
        boolean inSummary = false;
        String firstBody = "";
        for (String line : raw.lines().toList()) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            if (t.startsWith("#")) {
                String h = t.replaceFirst("^#+\\s*", "").strip();
                inSummary = h.contains("简介") || h.contains("优势") || h.contains("概要") || h.contains("总结") || h.equalsIgnoreCase("Summary");
                continue;
            }
            if (t.startsWith(">") || t.startsWith("---") || t.startsWith("|")) continue;
            String plain = t.replaceFirst("^[-*•]\\s+", "").strip();
            if (plain.length() < 8) continue;
            if (inSummary) return CareerPrivacy.field(plain);
            if (firstBody.isEmpty()) firstBody = plain;
        }
        return CareerPrivacy.field(firstBody);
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
                WHERE id=? AND coalesce(resume_kind,'MASTER')='MASTER' AND coalesce(generated_origin,'')<>'AI_OPTIMIZED'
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

    public static String sanitizedFact(Entry e) {
        String anchor=Objects.toString(e.factMeta().experienceAnchor(),"");
        if (CareerPrivacy.unsafe(e.content()) || CareerPrivacy.unsafe(anchor)) return "";
        return CareerPrivacy.resume((anchor.isBlank() ? "" : anchor+" · ")+e.content(),null);
    }

    /** 与简历定制共用同一复用边界；面试问题和轻量上下文以岗位词重合度优先选材。 */
    public List<String> forJob(Long trackId, Long masterId, String job, int limit) {
        return forJob(trackId,masterId,job,limit,false);
    }

    List<String> forJob(Long trackId, Long masterId, String job, int limit, boolean requireSameMaster) {
        String target=Objects.toString(job,"").toLowerCase(Locale.ROOT);
        return select(trackId).usable().stream()
                // 招呼语找不到原母版时仍可使用手工记录，不能扩大到其他母版。
                .filter(e -> e.factMeta().sourceResumeId()==null || (!requireSameMaster && masterId==null)
                        || Objects.equals(masterId,e.factMeta().sourceResumeId()))
                .map(CareerFactSelectorService::sanitizedFact).filter(s -> !s.isBlank()).distinct()
                .sorted(Comparator.comparingInt((String text)-> relevance(text,target)).reversed())
                .limit(limit).toList();
    }

    static int relevance(String value, String target) {
        String text=value.toLowerCase(Locale.ROOT);
        int hits=0;
        for (int i=0; i+1<text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i)) && target.contains(text.substring(i,i+2))) hits++;
        }
        return hits;
    }

    /** M2 在此结果上做岗位相关性排序和语义检查。复核列表只供核对，不参与自动引用。 */
    public Selection select(Long trackId) {
        return store.read(() -> {
            String time = now();
            var cache = new HashMap<Long, Optional<Source>>();
            var rows = store.db.query("""
                    SELECT * FROM agent_memory_item WHERE category='CAREER_FACT' AND owner_scope='USER'
                    AND status='ACTIVE' AND valid_from<=? AND (valid_to IS NULL OR valid_to>?)
                    AND (expires_at IS NULL OR expires_at>?)
                    AND (track_id IS NULL OR (track_id=? AND EXISTS(SELECT 1 FROM job_track t WHERE t.id=track_id)))
                    ORDER BY importance DESC,updated_at DESC
                    """, (r, i) -> row(r, cache), time, time, time, trackId);
            List<Entry> usable = new ArrayList<>();
            List<Entry> pending = new ArrayList<>();
            for (Entry e : rows) {
                if (e.factMeta()==null || e.factMeta().factOrigin()==Origin.AI_PROPOSED) continue;
                Scope scope = e.factMeta().reuseScope();
                if (scope != Scope.ALL_RELATED && !(scope == Scope.TRACK_ONLY && trackId != null && trackId.equals(e.trackId()))) continue;
                (e.needsRecheck() ? pending : usable).add(e);
            }
            return new Selection(usable, pending);
        });
    }
}
