package com.zeqi.application.agent;

import com.zeqi.application.career.AgentMemoryService;
import com.zeqi.application.career.CareerModels.*;
import com.zeqi.application.scoring.dto.M3DecisionModels;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.JobAnalysisQueueService;
import com.zeqi.application.scoring.service.JobIntelService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static com.zeqi.application.agent.AgentModels.*;

/**
 * M4 L2 写操作提案服务：所有参谋提议写入的经历素材、长期记忆与岗位一手情报必须先以 PENDING 预览卡落盘，
 * 经用户明确点击确认才写入业务表，并支持全字段快照防覆写撤销（绝不静默重评或静默写库）。
 */
@Service
public class AgentProposalService {
    public static final String TYPE_SAVE_CAREER_FACT = "SAVE_CAREER_FACT";
    public static final String TYPE_SAVE_MEMORY_NOTE = "SAVE_MEMORY_NOTE";
    public static final String TYPE_SAVE_JOB_INTEL = "SAVE_JOB_INTEL";

    private final AgentStore store;
    private final AgentMemoryService memoryService;
    private JobIntelService jobIntelService;
    private JobAnalysisQueueService jobAnalysisQueueService;

    @Autowired
    public AgentProposalService(AgentStore store, @Autowired(required = false) AgentMemoryService memoryService) {
        this.store = store;
        this.memoryService = memoryService;
    }

    @Autowired(required = false)
    public void setJobIntelService(JobIntelService jobIntelService) {
        this.jobIntelService = jobIntelService;
    }

    @Autowired(required = false)
    public void setJobAnalysisQueueService(JobAnalysisQueueService jobAnalysisQueueService) {
        this.jobAnalysisQueueService = jobAnalysisQueueService;
    }

    public ProposalDto proposeMemory(String sessionId, boolean isCareerFact, String title, String content,
                                     String experienceAnchor, String reuseScope, Long trackId, String category) {
        String cleanTitle = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(title), 40);
        String cleanContent = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(content), 400);
        if (cleanContent.isBlank()) throw new IllegalArgumentException("提案内容不能为空");
        if (cleanTitle.isBlank()) cleanTitle = isCareerFact ? "补充经历" : "求职偏好";

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("isCareerFact", isCareerFact);
        payload.put("title", cleanTitle);
        payload.put("content", cleanContent);
        if (isCareerFact) {
            payload.put("category", Category.CAREER_FACT.name());
            payload.put("experienceAnchor", AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(experienceAnchor), 120));
            String scope = reuseScope != null && !reuseScope.isBlank() ? reuseScope.trim().toUpperCase() : Scope.ALL_RELATED.name();
            if (!scope.equals("ALL_RELATED") && !scope.equals("TRACK_ONLY") && !scope.equals("PERSONAL_ONLY")) {
                scope = Scope.ALL_RELATED.name();
            }
            // B5: 指定方向缺失时绝不静默扩大为 ALL_RELATED，安全收窄为仅个人记录
            if (scope.equals("TRACK_ONLY") && trackId == null) scope = Scope.PERSONAL_ONLY.name();
            payload.put("reuseScope", scope);
            if (trackId != null) payload.put("trackId", trackId);
        } else {
            String cat = category != null && !category.isBlank() ? category.trim().toUpperCase() : Category.PREFERENCE_EXPLICIT.name();
            try {
                Category parsed = Category.valueOf(cat);
                if (parsed == Category.CAREER_FACT) cat = Category.PREFERENCE_EXPLICIT.name();
            } catch (IllegalArgumentException e) {
                cat = Category.PREFERENCE_EXPLICIT.name();
            }
            payload.put("category", cat);
            payload.put("ttlTier", "STAGE");
        }
        String type = isCareerFact ? TYPE_SAVE_CAREER_FACT : TYPE_SAVE_MEMORY_NOTE;
        return store.insertProposal(sessionId, type, cleanTitle, cleanContent, payload);
    }

    /**
     * C2: 生成岗位一手情报待确认提案卡（绝不静默入库、绝不带 [MCP] 前缀、绝不自动触发增量重评）。
     */
    public ProposalDto proposeJobIntel(
            String sessionId,
            String platform,
            Long jobId,
            Long trackId,
            String companyName,
            String jobTitle,
            String sourceType,
            String title,
            String summary,
            List<Map<String, Object>> candidateItems,
            String sourceOriginLabel,
            String conflictHint
    ) {
        if (jobId == null || jobId <= 0) {
            throw new IllegalArgumentException("请先关联一个具体的本地岗位，再记入一手情报");
        }
        String normPlatform = ScoringModels.normalizePlatform(platform);
        String normSourceType = M3DecisionModels.normalizeSourceType(sourceType);
        String cleanTitle = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(title), 60);
        if (cleanTitle.isBlank()) {
            cleanTitle = M3DecisionModels.sourceTypeLabel(normSourceType) + " · 参谋整理";
        }
        String cleanCompany = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(companyName), 80);
        String cleanJobTitle = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(jobTitle), 80);

        List<Map<String, Object>> normalizedItems = normalizeIntelItems(candidateItems);
        String cleanSummary = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(summary), 300);
        if (cleanSummary.isBlank() && !normalizedItems.isEmpty()) {
            cleanSummary = buildIntelContentFromItems(normalizedItems, "");
        }
        if (cleanSummary.isBlank()) {
            throw new IllegalArgumentException("请至少提供一条可核实的岗位情报内容");
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("platform", normPlatform);
        payload.put("jobId", jobId);
        if (trackId != null && trackId > 0) payload.put("trackId", trackId);
        payload.put("companyName", cleanCompany);
        payload.put("jobTitle", cleanJobTitle);
        payload.put("sourceType", normSourceType);
        payload.put("sourceOriginLabel", sourceOriginLabel != null && !sourceOriginLabel.isBlank()
                ? sourceOriginLabel.trim()
                : (M3DecisionModels.sourceTypeLabel(normSourceType) + " · 待本人确认"));
        payload.put("title", cleanTitle);
        payload.put("content", cleanSummary);
        payload.put("items", normalizedItems);
        if (conflictHint != null && !conflictHint.isBlank()) {
            payload.put("conflictHint", AgentEgressSanitizer.clip(conflictHint, 200));
        }

        return store.insertProposal(sessionId, TYPE_SAVE_JOB_INTEL, cleanTitle, cleanSummary, payload);
    }

    public ProposalDto confirm(String proposalId, Map<String, Object> overrides) {
        return store.write(() -> {
            ProposalDto prop = store.findProposal(proposalId);
            if (prop == null) throw new IllegalArgumentException("未找到该提案");
            if (!"PENDING".equals(prop.status())) throw new ConflictException("该提案已处理，请刷新查看");

            if (TYPE_SAVE_JOB_INTEL.equals(prop.proposalType())) {
                return confirmJobIntelInTx(prop, overrides);
            }
            if (memoryService == null) throw new IllegalStateException("职业资料服务尚未就绪");

            Map<String, Object> merged = new LinkedHashMap<>(prop.payload());
            if (overrides != null) merged.putAll(overrides);

            boolean isFact = TYPE_SAVE_CAREER_FACT.equals(prop.proposalType());
            String title = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(str(merged.get("title"), prop.title())), 40);
            String content = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(str(merged.get("content"), prop.summary())), 400);
            if (content.isBlank()) throw new IllegalArgumentException("提案内容不能为空");
            long rev = memoryService.workspaceRevision();

            Entry saved;
            if (isFact) {
                Scope scope = parseScope(str(merged.get("reuseScope"), "ALL_RELATED"));
                Long trackId = parseLong(merged.get("trackId"));
                // B5: 确认时选择 TRACK_ONLY 但未提供有效方向 ID，明确报错绝不静默扩权为 ALL_RELATED
                if (scope == Scope.TRACK_ONLY && (trackId == null || trackId <= 0)) {
                    throw new IllegalArgumentException("选择「仅指定求职方向」时请先指定具体求职方向");
                }
                String anchor = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(str(merged.get("experienceAnchor"), "")), 120);
                merged.put("title", title);
                merged.put("content", content);
                merged.put("reuseScope", scope.name());
                merged.put("experienceAnchor", anchor);
                if (scope == Scope.TRACK_ONLY) merged.put("trackId", trackId);
                else merged.remove("trackId");
                saved = memoryService.saveConfirmedAnswer(rev, new EntryInput(
                        Category.CAREER_FACT, title, content, "PERMANENT",
                        scope == Scope.TRACK_ONLY ? trackId : null, scope, null, anchor, ""));
            } else {
                Category cat = parseNoteCategory(str(merged.get("category"), "PREFERENCE_EXPLICIT"));
                String ttl = str(merged.get("ttlTier"), "STAGE");
                if (!ttl.equals("PERMANENT") && !ttl.equals("STAGE") && !ttl.equals("EPHEMERAL")) ttl = "STAGE";
                merged.put("title", title);
                merged.put("content", content);
                merged.put("category", cat.name());
                merged.put("ttlTier", ttl);
                saved = memoryService.save(rev, null, new EntryInput(
                        cat, title, content, ttl, null, null, null, null, null));
            }

            Map<String, String> snapMap = captureMemorySnapshot(saved.id(), saved.title(), saved.content());
            String snap = store.encode(snapMap);
            store.markProposalApplied(proposalId, "PENDING", title, content, merged, saved.id(), snap);
            return store.findProposal(proposalId);
        });
    }

    @SuppressWarnings("unchecked")
    private ProposalDto confirmJobIntelInTx(ProposalDto prop, Map<String, Object> overrides) {
        if (jobIntelService == null) throw new IllegalStateException("岗位一手情报服务尚未就绪");
        // 安全铁律：提案归属目标（platform/jobId/trackId）强制锁定原提案 payload，绝不允许 confirm 请求覆盖改写到别的岗位
        Map<String, Object> orig = prop.payload() != null ? prop.payload() : Map.of();
        Map<String, Object> merged = new LinkedHashMap<>(orig);
        if (overrides != null) {
            for (String editableKey : List.of("items", "title", "content", "sourceType")) {
                if (overrides.containsKey(editableKey)) {
                    merged.put(editableKey, overrides.get(editableKey));
                }
            }
        }

        String platform = ScoringModels.normalizePlatform(str(orig.get("platform"), "boss"));
        Long jobId = parseLong(orig.get("jobId"));
        Long trackId = parseLong(orig.get("trackId"));
        if (jobId == null || jobId <= 0) {
            throw new IllegalArgumentException("提案缺少有效的目标岗位标识");
        }
        String sourceType = M3DecisionModels.normalizeSourceType(str(merged.get("sourceType"), M3DecisionModels.SOURCE_HR_CHAT));
        String title = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(str(merged.get("title"), prop.title())), 80);
        if (title.isBlank()) title = M3DecisionModels.sourceTypeLabel(sourceType) + " · 参谋整理";

        boolean hadStructuredItems = (prop.payload().get("items") instanceof List<?> pl && !pl.isEmpty())
                || (overrides != null && overrides.containsKey("items"));
        List<Map<String, Object>> rawItems = merged.get("items") instanceof List<?> l
                ? (List<Map<String, Object>>) (List<?>) l
                : List.of();
        List<Map<String, Object>> cleanItems = normalizeIntelItems(rawItems);
        List<Map<String, Object>> selectedItems = cleanItems.stream()
                .filter(it -> !Boolean.FALSE.equals(it.get("selected")))
                .toList();

        String explicitNote = overrides != null && overrides.containsKey("content")
                ? AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(str(overrides.get("content"), "")), 2000)
                : "";
        if (hadStructuredItems && selectedItems.isEmpty() && explicitNote.isBlank()) {
            throw new IllegalArgumentException("请至少勾选一条有效岗位情报或填写补充说明后再确认入档");
        }
        String finalContent = !selectedItems.isEmpty()
                ? buildIntelContentFromItems(selectedItems, explicitNote)
                : (!explicitNote.isBlank()
                        ? explicitNote
                        : AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(str(merged.get("content"), prop.summary())), 2000));
        if (finalContent.isBlank()) {
            throw new IllegalArgumentException("请至少勾选一条岗位情报或填写补充说明后再确认入档");
        }

        M3DecisionModels.StructuredIntelFactsDto facts = buildStructuredFactsFromItems(selectedItems);
        M3DecisionModels.IntelUpsertRequest upsert = M3DecisionModels.IntelUpsertRequest.builder()
                .sourceType(sourceType)
                .title(title)
                .content(finalContent)
                .structuredFacts(facts.isEmpty() ? null : facts)
                // 硬铁律：确认保存情报绝不静默排队消耗重评额度，重新评估交由用户主动点选
                .triggerReeval(Boolean.FALSE)
                .trackId(trackId)
                .build();

        M3DecisionModels.JobIntelLogDto saved = jobIntelService.addIntelLog(platform, jobId, upsert);
        if (saved == null || saved.getId() == null) {
            throw new IllegalStateException("岗位情报入档失败，请稍后重试");
        }

        merged.put("title", title);
        merged.put("content", finalContent);
        merged.put("sourceType", sourceType);
        merged.put("items", cleanItems);
        merged.put("intelId", saved.getId());

        Map<String, String> snapMap = captureJobIntelSnapshot(saved.getId(), title, finalContent, sourceType);
        String snap = store.encode(snapMap);
        store.markProposalApplied(prop.id(), "PENDING", title, finalContent, merged, String.valueOf(saved.getId()), snap);
        return store.findProposal(prop.id());
    }

    public ProposalDto reject(String proposalId) {
        return store.write(() -> {
            ProposalDto prop = store.findProposal(proposalId);
            if (prop == null) throw new IllegalArgumentException("未找到该提案");
            if (!"PENDING".equals(prop.status())) throw new ConflictException("该提案已处理");
            store.markProposalStatus(proposalId, "PENDING", "REJECTED", null, null);
            return store.findProposal(proposalId);
        });
    }

    /** 撤销已采纳的提案：全字段快照核对，防止误删用户二次手改内容（支持记忆与岗位一手情报）。 */
    public ProposalDto undo(String proposalId) {
        return store.write(() -> {
            ProposalDto prop = store.findProposal(proposalId);
            if (prop == null) throw new IllegalArgumentException("未找到该提案");
            if (!"APPLIED".equals(prop.status()) || prop.appliedTargetId() == null) {
                throw new ConflictException("只有已确认生效的提案才能撤销");
            }
            if (TYPE_SAVE_JOB_INTEL.equals(prop.proposalType())) {
                return undoJobIntelInTx(prop);
            }
            if (memoryService == null) throw new IllegalStateException("职业资料服务尚未就绪");
            String snapJson = store.readProposalSnapshot(proposalId);
            var snap = store.decode(snapJson, new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {}, Map.<String, String>of());
            String targetId = prop.appliedTargetId();

            var rows = store.db.queryForList(
                    "SELECT status,locked,title,content,category,track_id,fact_meta_json FROM agent_memory_item WHERE id=?",
                    targetId);
            if (!rows.isEmpty()) {
                var row = rows.getFirst();
                if ("ACTIVE".equals(row.get("status"))) {
                    if (Integer.valueOf(1).equals(row.get("locked"))) {
                        throw new ConflictException("该条记录已被你锁定，请先在「我的资料」中解锁后再处理");
                    }
                    boolean unchanged = Objects.equals(snap.getOrDefault("title", ""), Objects.toString(row.get("title"), ""))
                            && Objects.equals(snap.getOrDefault("content", ""), Objects.toString(row.get("content"), ""))
                            && (!snap.containsKey("category") || Objects.equals(snap.get("category"), Objects.toString(row.get("category"), "")))
                            && (!snap.containsKey("trackId") || Objects.equals(snap.get("trackId"), Objects.toString(row.get("track_id"), "")))
                            && (!snap.containsKey("factMetaJson") || Objects.equals(snap.get("factMetaJson"), Objects.toString(row.get("fact_meta_json"), "")));
                    if (!unchanged) {
                        throw new ConflictException("你在采纳后已手动修改过这条记录，为防误删请前往「我的资料」单独管理");
                    }
                    memoryService.reject(memoryService.workspaceRevision(), targetId);
                }
            }
            store.markProposalStatus(proposalId, "APPLIED", "UNDONE", targetId, snapJson);
            return store.findProposal(proposalId);
        });
    }

    private ProposalDto undoJobIntelInTx(ProposalDto prop) {
        if (jobIntelService == null) throw new IllegalStateException("岗位一手情报服务尚未就绪");
        Long intelId = parseLong(prop.appliedTargetId());
        String snapJson = store.readProposalSnapshot(prop.id());
        var snap = store.decode(snapJson, new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {}, Map.<String, String>of());
        if (intelId != null && intelId > 0) {
            var rows = store.db.queryForList(
                    "SELECT source_type,title,content,qa_answers_json,structured_facts_json,images_json,updated_at FROM job_intel_log WHERE id=?",
                    intelId);
            if (!rows.isEmpty()) {
                var row = rows.getFirst();
                boolean unchanged = Objects.equals(snap.getOrDefault("sourceType", ""), Objects.toString(row.get("source_type"), ""))
                        && Objects.equals(snap.getOrDefault("title", ""), Objects.toString(row.get("title"), ""))
                        && Objects.equals(snap.getOrDefault("content", ""), Objects.toString(row.get("content"), ""))
                        && Objects.equals(snap.getOrDefault("qaAnswersJson", ""), Objects.toString(row.get("qa_answers_json"), ""))
                        && Objects.equals(snap.getOrDefault("structuredFactsJson", ""), Objects.toString(row.get("structured_facts_json"), ""))
                        && Objects.equals(snap.getOrDefault("imagesJson", ""), Objects.toString(row.get("images_json"), ""))
                        && (!snap.containsKey("updatedAt") || Objects.equals(snap.get("updatedAt"), Objects.toString(row.get("updated_at"), "")));
                if (!unchanged) {
                    throw new ConflictException("你在入档后已手动修改或补充过这条岗位情报，为防误删请前往岗位详情「一手情报」单独管理");
                }
                jobIntelService.deleteIntelLog(intelId);
            }
        }
        store.markProposalStatus(prop.id(), "APPLIED", "UNDONE", prop.appliedTargetId(), snapJson);
        return store.findProposal(prop.id());
    }

    /** C2: 用户在确认记入岗位情报后，主动点击「重新评估这个岗位」才触发异步增量重评排队。 */
    public Map<String, Object> triggerReevalForAppliedIntel(String proposalId) {
        ProposalDto prop = store.findProposal(proposalId);
        if (prop == null) throw new IllegalArgumentException("未找到该提案");
        if (!TYPE_SAVE_JOB_INTEL.equals(prop.proposalType()) || !"APPLIED".equals(prop.status())) {
            throw new ConflictException("请先确认记入岗位档案，再发起重新评估");
        }
        String platform = ScoringModels.normalizePlatform(str(prop.payload().get("platform"), "boss"));
        Long jobId = parseLong(prop.payload().get("jobId"));
        Long trackId = parseLong(prop.payload().get("trackId"));
        if (jobId == null || jobId <= 0) {
            throw new IllegalArgumentException("该提案缺少目标岗位标识");
        }
        if (jobAnalysisQueueService == null) {
            return Map.of("queued", false, "reason", "QUEUE_UNAVAILABLE", "message", "深度研判队列尚未就绪，可前往岗位详情手动点击重新研判");
        }
        try {
            JobAnalysisQueueService.EnqueueResult enq =
                    jobAnalysisQueueService.enqueueJobs(platform, List.of(jobId), false, trackId);
            boolean queued = enq != null && enq.queuedTasks() != null && !enq.queuedTasks().isEmpty();
            if (queued) {
                return Map.of("queued", true, "reason", "QUEUED", "message", "已加入深度研判队列，正在结合新情报重新评估该岗位");
            }
            if (enq != null && enq.skippedDuplicateCount() > 0) {
                return Map.of("queued", false, "reason", "ALREADY_IN_QUEUE", "message", "该岗位已在研判队列中，请稍候查看更新后的评分");
            }
            return Map.of("queued", false, "reason", "SKIPPED", "message", "暂未入队，可前往岗位详情页手动点击重新研判");
        } catch (IllegalStateException noAi) {
            return Map.of("queued", false, "reason", "NO_AI", "message", "当前为本机免费模式，情报已妥善留档；开启 AI 能力后可一键增量重评");
        }
    }

    private Map<String, String> captureMemorySnapshot(String entryId, String fallbackTitle, String fallbackContent) {
        Map<String, String> snap = new LinkedHashMap<>();
        snap.put("entryId", entryId);
        var rows = store.db.queryForList(
                "SELECT title,content,category,track_id,fact_meta_json FROM agent_memory_item WHERE id=?", entryId);
        if (!rows.isEmpty()) {
            var row = rows.getFirst();
            snap.put("title", Objects.toString(row.get("title"), ""));
            snap.put("content", Objects.toString(row.get("content"), ""));
            snap.put("category", Objects.toString(row.get("category"), ""));
            snap.put("trackId", Objects.toString(row.get("track_id"), ""));
            snap.put("factMetaJson", Objects.toString(row.get("fact_meta_json"), ""));
        } else {
            snap.put("title", Objects.toString(fallbackTitle, ""));
            snap.put("content", Objects.toString(fallbackContent, ""));
        }
        return snap;
    }

    private Map<String, String> captureJobIntelSnapshot(Long intelId, String fallbackTitle, String fallbackContent, String fallbackSourceType) {
        Map<String, String> snap = new LinkedHashMap<>();
        snap.put("intelId", String.valueOf(intelId));
        var rows = store.db.queryForList(
                "SELECT source_type,title,content,qa_answers_json,structured_facts_json,images_json,updated_at FROM job_intel_log WHERE id=?", intelId);
        if (!rows.isEmpty()) {
            var row = rows.getFirst();
            snap.put("sourceType", Objects.toString(row.get("source_type"), ""));
            snap.put("title", Objects.toString(row.get("title"), ""));
            snap.put("content", Objects.toString(row.get("content"), ""));
            snap.put("qaAnswersJson", Objects.toString(row.get("qa_answers_json"), ""));
            snap.put("structuredFactsJson", Objects.toString(row.get("structured_facts_json"), ""));
            snap.put("imagesJson", Objects.toString(row.get("images_json"), ""));
            snap.put("updatedAt", Objects.toString(row.get("updated_at"), ""));
        } else {
            snap.put("sourceType", fallbackSourceType);
            snap.put("title", fallbackTitle);
            snap.put("content", fallbackContent);
            snap.put("qaAnswersJson", "");
            snap.put("structuredFactsJson", "");
            snap.put("imagesJson", "");
        }
        return snap;
    }

    static List<Map<String, Object>> normalizeIntelItems(List<Map<String, Object>> rawItems) {
        if (rawItems == null || rawItems.isEmpty()) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        int idx = 1;
        for (Map<String, Object> raw : rawItems) {
            if (raw == null) continue;
            String label = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(str(raw.get("label"), "")), 24);
            String value = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(str(raw.get("value"), "")), 160);
            if (value.isBlank()) continue;
            if (label.isBlank()) label = "关键信息 " + idx;
            String fieldKey = str(raw.get("fieldKey"), "otherTerms");
            // 确定性缺失或非法时默认按 UNCERTAIN（待核实）处理，绝不把未确认条款误计入 Offer 测算
            String certainty = str(raw.get("certainty"), "UNCERTAIN").toUpperCase(Locale.ROOT);
            if (!certainty.equals("CONFIRMED") && !certainty.equals("TYPICAL") && !certainty.equals("UNCERTAIN")) {
                certainty = "UNCERTAIN";
            }
            boolean selected = !Boolean.FALSE.equals(raw.get("selected"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", str(raw.get("id"), "intel-" + idx));
            item.put("label", label);
            item.put("fieldKey", fieldKey);
            item.put("value", value);
            item.put("certainty", certainty);
            item.put("selected", selected);
            out.add(item);
            idx++;
            if (out.size() >= 8) break;
        }
        return out;
    }

    static String buildIntelContentFromItems(List<Map<String, Object>> items, String extraNote) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> it : items) {
            String label = str(it.get("label"), "");
            String value = str(it.get("value"), "");
            String certainty = str(it.get("certainty"), "CONFIRMED");
            String suffix = "TYPICAL".equals(certainty) ? "（口头通常情况，非明确保证）"
                    : "UNCERTAIN".equals(certainty) ? "（待进一步核实）" : "";
            if (!sb.isEmpty()) sb.append("\n");
            sb.append("- ").append(label).append("：").append(value).append(suffix);
        }
        if (extraNote != null && !extraNote.isBlank()) {
            if (!sb.isEmpty()) sb.append("\n");
            sb.append(extraNote.trim());
        }
        return AgentEgressSanitizer.clip(sb.toString(), 2000);
    }

    /**
     * 严格的数据可信度门禁（宁留原话，绝不硬猜）：
     * 1. 仅 certainty == CONFIRMED 才允许写入参与 Offer 年薪/时薪测算的结构化数值与作息字段；
     *    TYPICAL（通常情况/非明确保证）与 UNCERTAIN（待核实）一律仅保留原话在 content / otherTerms；
     * 2. 金额字段必须具备明确无歧义的单值与单位（万/w→×10，k/K/千→原值，元/块→÷1000），
     *    凡含区间（-/~/至/到）或“个月/薪/天/小时”口径一律不硬塞进 *K 字段，防止测算失真。
     */
    static M3DecisionModels.StructuredIntelFactsDto buildStructuredFactsFromItems(List<Map<String, Object>> items) {
        M3DecisionModels.StructuredIntelFactsDto.StructuredIntelFactsDtoBuilder b = M3DecisionModels.StructuredIntelFactsDto.builder();
        List<String> otherParts = new ArrayList<>();
        for (Map<String, Object> it : items) {
            String key = str(it.get("fieldKey"), "otherTerms");
            String val = str(it.get("value"), "");
            String label = str(it.get("label"), "");
            String certainty = str(it.get("certainty"), "UNCERTAIN").toUpperCase(Locale.ROOT);
            if (val.isBlank()) continue;
            if (!"CONFIRMED".equals(certainty)) {
                String tag = "TYPICAL".equals(certainty) ? "（通常情况）" : "（待核实）";
                otherParts.add(label + "：" + val + tag);
                continue;
            }
            switch (key) {
                case "workSchedule" -> {
                    String mapped = mapWorkSchedule(val);
                    if (mapped != null) b.workSchedule(mapped);
                    else otherParts.add(label + "：" + val);
                }
                case "monthlySalaryK" -> {
                    Double numK = parseConfirmedMoneyK(val, true);
                    if (numK != null && numK > 0 && numK < 500) b.monthlySalaryK(numK);
                    else otherParts.add(label + "：" + val);
                }
                case "salaryMonths" -> {
                    Double num = !looksLikeRange(val) ? extractFirstNumber(val) : null;
                    if (num != null && num >= 12 && num <= 24) b.salaryMonths(num);
                    else otherParts.add(label + "：" + val);
                }
                case "annualBonusK" -> {
                    Double numK = parseConfirmedMoneyK(val, false);
                    if (numK != null && numK >= 0 && numK < 5000) b.annualBonusK(numK);
                    else otherParts.add(label + "：" + val);
                }
                case "probationMonths" -> {
                    Double num = !looksLikeRange(val) ? extractFirstNumber(val) : null;
                    if (num != null && num >= 1 && num <= 12) b.probationMonths(num.intValue());
                    else otherParts.add(label + "：" + val);
                }
                case "probationDiscountPct" -> {
                    Integer pct = !looksLikeRange(val) ? extractProbationPct(val) : null;
                    if (pct != null && pct >= 50 && pct <= 100) b.probationDiscountPct(pct);
                    else otherParts.add(label + "：" + val);
                }
                case "teamSize" -> b.teamSize(AgentEgressSanitizer.clip(val, 60));
                case "reportTo" -> b.reportTo(AgentEgressSanitizer.clip(val, 60));
                case "benefitsSummary" -> b.benefitsSummary(AgentEgressSanitizer.clip(val, 200));
                case "conversionRate" -> b.conversionRate(AgentEgressSanitizer.clip(val, 80));
                case "offerDeadline" -> b.offerDeadline(AgentEgressSanitizer.clip(val, 60));
                default -> otherParts.add(label + "：" + val);
            }
        }
        if (!otherParts.isEmpty()) {
            b.otherTerms(AgentEgressSanitizer.clip(String.join("；", otherParts), 300));
        }
        return b.build();
    }

    private static boolean looksLikeRange(String raw) {
        return raw != null && java.util.regex.Pattern.compile("\\d\\s*[-–—−~～至到]\\s*\\d").matcher(raw).find();
    }

    /** 轻量单值金额解析（单位：K），仅认明确单位，歧义/区间/月数口径返回 null 退回原话文本。 */
    private static Double parseConfirmedMoneyK(String raw, boolean isMonthly) {
        if (raw == null || raw.isBlank() || looksLikeRange(raw)) return null;
        String s = raw.replace(",", "").replace("，", "").trim();
        String lower = s.toLowerCase(Locale.ROOT);
        // 拒绝把“2个月”“14薪”“200元/天”“年薪”等非 K 金额口径硬塞进 *K 字段
        if (lower.contains("个月") || lower.contains("日薪")
                || lower.contains("/天") || lower.contains("每天") || lower.contains("/日")
                || lower.contains("/时") || lower.contains("小时")) {
            return null;
        }
        if (!isMonthly && (lower.contains("薪") || lower.contains("月薪"))) return null;
        if (isMonthly && (lower.contains("年薪") || lower.contains("/年") || lower.contains("每年") || lower.contains("总包"))) {
            return null;
        }
        // 仅允许明确带单位的单一金额（万/w、k/K/千、元/块）
        var m = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(万|w|k|千|元|块)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(s);
        if (!m.find()) return null;
        if (m.find()) return null; // 出现多个金额时不做猜测，留原话
        m.reset();
        m.find();
        double val;
        try { val = Double.parseDouble(m.group(1)); } catch (NumberFormatException e) { return null; }
        String unit = m.group(2).toLowerCase(Locale.ROOT);
        return switch (unit) {
            case "万", "w" -> Math.round(val * 100.0) / 10.0; // ×10 并保留 1 位小数
            case "k", "千" -> Math.round(val * 10.0) / 10.0;
            case "元", "块" -> Math.round((val / 1000.0) * 10.0) / 10.0;
            default -> null;
        };
    }

    private static String mapWorkSchedule(String raw) {
        String s = raw.toUpperCase(Locale.ROOT);
        if (s.contains("大小周") || s.contains("BIG_SMALL")) return M3DecisionModels.SCHEDULE_BIG_SMALL;
        if (s.contains("996") || s.contains("单休")) return M3DecisionModels.SCHEDULE_996;
        if (s.contains("995")) return M3DecisionModels.SCHEDULE_995;
        if (s.contains("弹性") || s.contains("FLEXIBLE")) return M3DecisionModels.SCHEDULE_FLEXIBLE;
        if (s.contains("965") || s.contains("双休")) return M3DecisionModels.SCHEDULE_965;
        return null;
    }

    private static Double extractFirstNumber(String raw) {
        var m = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)").matcher(raw);
        if (!m.find()) return null;
        try { return Double.parseDouble(m.group(1)); } catch (NumberFormatException ignored) { return null; }
    }

    private static Integer extractProbationPct(String raw) {
        if (raw.contains("不打折") || raw.contains("全额")) return 100;
        if (raw.contains("八折") || raw.contains("8折")) return 80;
        if (raw.contains("九折") || raw.contains("9折")) return 90;
        if (raw.contains("八五折") || raw.contains("85折")) return 85;
        Double num = extractFirstNumber(raw);
        if (num == null) return null;
        int n = num.intValue();
        if (n >= 50 && n <= 100) return n;
        if (n >= 5 && n <= 10) return n * 10;
        return null;
    }

    private static String str(Object o, String fallback) {
        if (o == null) return fallback;
        String s = String.valueOf(o).strip();
        return s.isEmpty() ? fallback : s;
    }

    private static Long parseLong(Object o) {
        if (o instanceof Number n) return n.longValue();
        if (o instanceof String s && !s.isBlank()) {
            try { return Long.parseLong(s.trim()); } catch (NumberFormatException ignore) {}
        }
        return null;
    }

    private static Scope parseScope(String raw) {
        try { return Scope.valueOf(raw.trim().toUpperCase()); }
        catch (Exception e) { return Scope.ALL_RELATED; }
    }

    private static Category parseNoteCategory(String raw) {
        try {
            Category c = Category.valueOf(raw.trim().toUpperCase());
            return c == Category.CAREER_FACT ? Category.PREFERENCE_EXPLICIT : c;
        } catch (Exception e) {
            return Category.PREFERENCE_EXPLICIT;
        }
    }
}
