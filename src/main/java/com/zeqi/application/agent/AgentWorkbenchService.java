package com.zeqi.application.agent;

import com.zeqi.application.ai.AiRoutingModels.AiScene;
import com.zeqi.application.ai.service.AiTokenUsageService;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

import static com.zeqi.application.agent.AgentModels.*;

/**
 * M4-A 0-Token 动态求职工作台服务：
 * 完全基于本地 SQLite 确定性查询生成今日提醒与最值得执行的下一步动作，
 * 不消耗任何 Token，0-Key 用户与模型配置用户均可即时获得清晰引导。
 */
@Service
public class AgentWorkbenchService {

    private final AgentStore store;
    private final AgentRuntimeService runtime;
    private final AiTokenUsageService tokenUsageService;
    private final PlatformJobAdapterRegistry adapters;

    public AgentWorkbenchService(
            AgentStore store,
            AgentRuntimeService runtime,
            AiTokenUsageService tokenUsageService
    ) {
        this(store, runtime, tokenUsageService, null);
    }

    @Autowired
    public AgentWorkbenchService(
            AgentStore store,
            AgentRuntimeService runtime,
            @Autowired(required = false) AiTokenUsageService tokenUsageService,
            @Autowired(required = false) PlatformJobAdapterRegistry adapters
    ) {
        this.store = store;
        this.runtime = runtime;
        this.tokenUsageService = tokenUsageService;
        this.adapters = adapters;
    }

    public WorkbenchBrief buildBrief() {
        return store.read(() -> {
            int masterCount = count("SELECT count(*) FROM user_resume WHERE coalesce(resume_kind,'MASTER')='MASTER' AND coalesce(generated_origin,'')<>'AI_OPTIMIZED'");
            int tailoredCount = count("SELECT count(*) FROM user_resume WHERE resume_kind='TAILORED'");
            int trackCount = count("SELECT count(*) FROM job_track WHERE coalesce(enabled,1)=1");
            int activeMemoryCount = count("SELECT count(*) FROM agent_memory_item WHERE status='ACTIVE'");
            String activeMasterTitle = queryFirstString("""
                    SELECT title FROM user_resume
                    WHERE coalesce(resume_kind,'MASTER')='MASTER' AND coalesce(generated_origin,'')<>'AI_OPTIMIZED'
                    ORDER BY is_active DESC, updated_at DESC LIMIT 1
                    """);
            int pendingProposals = store.countPendingProposals();

            String cutoff24h = LocalDateTime.now().minusHours(24).toString().substring(0, 19);
            int recentJobs = countRecentJobs(cutoff24h);
            int highScoreJobs = count("""
                    SELECT count(DISTINCT e.platform||':'||e.job_key) FROM job_evaluation e
                    WHERE e.grade IN ('S','A') AND coalesce(e.stale_flag,0)=0 AND coalesce(e.veto_triggered,0)=0
                      AND NOT EXISTS (
                        SELECT 1 FROM job_application_tracker t
                        WHERE t.platform=e.platform AND t.job_key=e.job_key AND t.removed_at IS NULL
                      )
                    """);
            int riskJobs = count("""
                    SELECT count(DISTINCT e.platform||':'||e.job_key) FROM job_evaluation e
                    WHERE coalesce(e.veto_triggered,0)=1 AND coalesce(e.stale_flag,0)=0
                      AND NOT EXISTS (
                        SELECT 1 FROM job_application_tracker t
                        WHERE t.platform=e.platform AND t.job_key=e.job_key AND t.removed_at IS NULL
                      )
                    """);

            List<WorkbenchHighlight> highlights = new ArrayList<>();
            List<WorkbenchProgressItem> progress = new ArrayList<>();

            boolean aiConfigured = runtime.isAiConfigured();
            boolean agentEnabled = store.isAgentEnabled();
            boolean chatReady = aiConfigured && agentEnabled;

            // 1. 冷启动优先级：没简历 -> 先引导上传；有简历没岗位 -> 引导去采集/探索
            if (masterCount == 0) {
                highlights.add(new WorkbenchHighlight(
                        "ONBOARDING",
                        "从上传你的第一份简历开始",
                        "上传 PDF、Word 或直接粘贴文本，择栖会自动本地脱敏并帮你整理核心优势与求职起点。",
                        "前往上传简历",
                        "NAVIGATE",
                        "/resumes",
                        null
                ));
            } else if (recentJobs > 0 || highScoreJobs > 0) {
                String title = recentJobs > 0
                        ? "近 24 小时新发现 " + recentJobs + " 个岗位"
                        : "当前岗位库共有 " + highScoreJobs + " 个 S/A 级高匹配岗位";
                String detail;
                if (recentJobs > 0) {
                    detail = (highScoreJobs > 0
                            ? "当前库内累计 " + highScoreJobs + " 个 S/A 级待处理优质岗"
                            : "已按你的条件完成初步筛选")
                            + (riskJobs > 0 ? "，另有 " + riskJobs + " 个触发了红线风险提示。" : "。");
                } else {
                    detail = "已按你的求职条件完成评估"
                            + (riskJobs > 0 ? "，另有 " + riskJobs + " 个触发了红线风险提示。" : "。");
                }
                highlights.add(new WorkbenchHighlight(
                        "RECOMMENDATION",
                        title,
                        detail,
                        chatReady ? "让参谋挑 3 个优先投" : "查看推荐岗位",
                        chatReady ? "CHAT_PROMPT" : "NAVIGATE",
                        "/explore",
                        "帮我从本地岗位库里挑出最值得优先投递的 3 个岗位，结合我的简历说明原因和需要注意的风险。"
                ));
            } else if (trackCount == 0) {
                highlights.add(new WorkbenchHighlight(
                        "EXPLORE",
                        "简历已就绪，下一步设置求职方向",
                        "填好目标城市、期望薪资和关注职位，就可以开始自动筛选好岗位。",
                        "设置求职意向",
                        "NAVIGATE",
                        "/preferences",
                        null
                ));
            } else {
                highlights.add(new WorkbenchHighlight(
                        "READY",
                        "简历与求职方向已就绪",
                        "前往招聘平台采集一批岗位，或直接把心仪岗位的 JD 贴给我帮你把关、改简历。",
                        "去探索寻岗",
                        "NAVIGATE",
                        "/explore",
                        null
                ));
            }

            // 2. 近期求职进展卡片（面试提醒 -> 未采纳定制草稿 -> 已深度研判但尚未定制简历的优质岗位）
            collectInterviewProgress(progress, chatReady);
            collectPendingDraftProgress(progress, 3 - progress.size());
            collectAnalyzedPendingTailorProgress(progress, 3 - progress.size(), chatReady);

            // 3. 多次投递暂无回复的复盘提醒
            int sentTotal = count("SELECT count(*) FROM job_application_tracker WHERE removed_at IS NULL AND stage IN ('DELIVERED','APPLIED','VIEWED','REPLIED','INTERVIEW_SCHEDULED','INTERVIEWING','OFFER')");
            int repliedTotal = count("SELECT count(*) FROM job_application_tracker WHERE removed_at IS NULL AND stage IN ('REPLIED','INTERVIEW_SCHEDULED','INTERVIEWING','OFFER')");
            if (sentTotal >= 5 && repliedTotal == 0 && progress.size() < 3) {
                progress.add(new WorkbenchProgressItem(
                        "REVIEW", null, null, null,
                        "近期投递复盘",
                        "已投递 " + sentTotal + " 个岗位，暂未收到面试回复",
                        "可以对照岗位要求检查简历重点是否前置，或让参谋帮你做一次通用简历体检。",
                        chatReady ? "帮我排查卡点" : "去简历中心体检",
                        chatReady ? "CHAT_PROMPT" : "NAVIGATE",
                        "/resumes",
                        "我最近投递了几个岗位回复较少，请结合我的简历和最近的岗位帮我分析可能原因并给出改进建议。"
                ));
            }

            String greeting = timeGreeting();
            int focusCount = highlights.size() + progress.size();
            String headline = masterCount == 0
                    ? "欢迎来到择栖，先放好你的第一份简历，剩下的交给我配合你完成。"
                    : focusCount > 0
                        ? "今天有 " + focusCount + " 件事值得你留意，也可以直接告诉我你想解决什么问题。"
                        : "一切都已就绪，有什么求职问题直接告诉我。";

            long budget = store.dailyTokenBudget();
            long todayTokens = tokenUsageService != null
                    ? tokenUsageService.getTodayTokens(Set.of(AiScene.AGENT_CHAT, AiScene.MEMORY_CONSOLIDATE))
                    : 0L;

            return new WorkbenchBrief(
                    greeting,
                    headline,
                    aiConfigured,
                    agentEnabled,
                    aiConfigured ? runtime.activeModelName() : "",
                    budget,
                    todayTokens,
                    masterCount,
                    tailoredCount,
                    trackCount,
                    activeMemoryCount,
                    activeMasterTitle,
                    recentJobs,
                    highScoreJobs,
                    riskJobs,
                    pendingProposals,
                    highlights,
                    progress,
                    store.listSessions(12)
            );
        });
    }

    private void collectInterviewProgress(List<WorkbenchProgressItem> progress, boolean chatReady) {
        try {
            var rows = store.db.queryForList("""
                    SELECT platform, job_key, source_row_id, track_id, company_name, job_name, stage, next_action_at
                    FROM job_application_tracker
                    WHERE removed_at IS NULL AND stage IN ('INTERVIEW_SCHEDULED','INTERVIEWING')
                    ORDER BY coalesce(next_action_at, updated_at) ASC LIMIT 2
                    """);
            for (var r : rows) {
                String platform = Objects.toString(r.get("platform"), "boss");
                String jobKey = Objects.toString(r.get("job_key"), "").trim();
                Long jobId = r.get("source_row_id") instanceof Number n ? n.longValue() : null;
                Long trackId = r.get("track_id") instanceof Number n && n.longValue() > 0 ? n.longValue() : null;
                if (trackId == null && !jobKey.isBlank()) {
                    trackId = resolveTrackIdFromEvaluation(platform, jobKey);
                }
                String company = Objects.toString(r.get("company_name"), "目标公司");
                String title = Objects.toString(r.get("job_name"), "目标岗位");
                String nextAt = Objects.toString(r.get("next_action_at"), "");
                String summary = !nextAt.isBlank()
                        ? "已安排面试（" + nextAt.replace('T', ' ').substring(0, Math.min(16, nextAt.length())) + "），建议提前过一遍针对你真实经历的面试追问。"
                        : "正在面试推进中，可结合你的补充经历梳理 STAR 回答要点。";
                progress.add(new WorkbenchProgressItem(
                        "INTERVIEW", platform, jobId, trackId, company, title, summary,
                        chatReady ? "帮我准备面试" : "查看面试与 Offer",
                        chatReady ? "CHAT_PROMPT" : "NAVIGATE",
                        "/offers",
                        "请结合我的简历和已确认经历，帮我准备「" + company + " · " + title + "」的面试重点与高频追问。"
                ));
            }
        } catch (Exception ignored) {}
    }

    private Long resolveTrackIdFromEvaluation(String platform, String jobKey) {
        try {
            var evals = store.db.queryForList("""
                    SELECT track_id FROM job_evaluation
                    WHERE platform=? AND job_key=? AND eval_stage='AI_DEEP' AND track_id IS NOT NULL AND track_id > 0
                    ORDER BY CASE WHEN interview_prep_json IS NOT NULL AND trim(interview_prep_json)<>'' THEN 0 ELSE 1 END,
                             updated_at DESC
                    LIMIT 1
                    """, platform, jobKey);
            if (!evals.isEmpty() && evals.getFirst().get("track_id") instanceof Number n && n.longValue() > 0) {
                return n.longValue();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void collectPendingDraftProgress(List<WorkbenchProgressItem> progress, int maxItems) {
        if (maxItems <= 0) return;
        try {
            var rows = store.db.queryForList("""
                    SELECT id, target_platform, target_job_id, target_track_id, target_company_name, target_job_title, title
                    FROM user_resume
                    WHERE resume_kind='TAILORED'
                      AND pending_candidate_json IS NOT NULL
                      AND trim(pending_candidate_json)<>''
                    ORDER BY updated_at DESC LIMIT ?
                    """, maxItems);
            for (var r : rows) {
                Long id = r.get("id") instanceof Number n ? n.longValue() : null;
                if (id == null) continue;
                String platform = Objects.toString(r.get("target_platform"), "");
                Long jobId = r.get("target_job_id") instanceof Number n ? n.longValue() : null;
                Long trackId = r.get("target_track_id") instanceof Number n ? n.longValue() : null;
                String company = Objects.toString(r.get("target_company_name"), "").trim();
                String jobTitle = Objects.toString(r.get("target_job_title"), "").trim();
                String title = !jobTitle.isBlank() ? jobTitle : Objects.toString(r.get("title"), "定制简历草稿");
                progress.add(new WorkbenchProgressItem(
                        "DRAFT_PENDING", platform.isBlank() ? null : platform, jobId, trackId,
                        company.isBlank() ? "待采纳简历草稿" : company,
                        title,
                        "这份岗位定制简历草稿尚未确认采纳，核对修改对比后即可转为投递定稿。",
                        "继续完善草稿",
                        "NAVIGATE",
                        "/resumes?tab=tailored&resumeId=" + id,
                        null
                ));
            }
        } catch (Exception ignored) {}
    }

    private void collectAnalyzedPendingTailorProgress(List<WorkbenchProgressItem> progress, int maxItems, boolean chatReady) {
        if (maxItems <= 0) return;
        try {
            // 仅提醒尚未投递、无红线否决且达到 S/A 级的高优先深度研判岗位，避免拿 B/C 级备选岗凑数（#2）
            var rows = store.db.queryForList("""
                    SELECT e.platform, e.source_row_id, e.track_id, e.company_name, e.grade, e.total_score
                    FROM job_evaluation e
                    WHERE e.eval_stage='AI_DEEP' AND coalesce(e.stale_flag,0)=0
                      AND e.grade IN ('S','A') AND coalesce(e.veto_triggered,0)=0
                      AND e.source_row_id IS NOT NULL
                      AND NOT EXISTS (
                        SELECT 1 FROM job_application_tracker t
                        WHERE t.platform=e.platform AND t.job_key=e.job_key AND t.removed_at IS NULL
                      )
                      AND NOT EXISTS (
                        SELECT 1 FROM user_resume r
                        WHERE r.resume_kind='TAILORED' AND r.target_platform=e.platform
                          AND r.target_job_id=e.source_row_id AND coalesce(r.has_accepted,0)=1
                      )
                    ORDER BY e.total_score DESC, e.updated_at DESC LIMIT ?
                    """, maxItems + 4);
            int added = 0;
            for (var r : rows) {
                if (added >= maxItems) break;
                String platform = ScoringModels.normalizePlatform(Objects.toString(r.get("platform"), "boss"));
                Long jobId = r.get("source_row_id") instanceof Number n ? n.longValue() : null;
                if (isJobInactiveOrDelivered(platform, jobId)) continue;
                Long trackId = r.get("track_id") instanceof Number n ? n.longValue() : null;
                String company = Objects.toString(r.get("company_name"), "目标公司");
                String title = resolveJobTitle(platform, jobId);
                String grade = Objects.toString(r.get("grade"), "");
                String summary = "已完成深度研判" + (!grade.isBlank() ? "（" + grade + " 级）" : "") + "，尚未生成针对该岗位的定稿简历。";
                progress.add(new WorkbenchProgressItem(
                        "TAILOR_PENDING", platform, jobId, trackId, company, title, summary,
                        chatReady ? "继续优化简历" : "前往简历中心",
                        chatReady ? "CHAT_PROMPT" : "NAVIGATE",
                        "/resumes?tab=tailored&platform=" + platform + (jobId != null ? "&jobId=" + jobId : ""),
                        "请帮我针对「" + company + " · " + title + "」生成一份针对性定制简历草稿。"
                ));
                added++;
            }
        } catch (Exception ignored) {}
    }

    private boolean isJobInactiveOrDelivered(String platform, Long jobId) {
        if (jobId == null || adapters == null) return false;
        try {
            CanonicalJob job = adapters.find(platform).map(a -> a.getJobById(jobId)).orElse(null);
            if (job == null) return false;
            if (Boolean.TRUE.equals(job.getUserIgnored()) || Boolean.TRUE.equals(job.getUserArchived())) return true;
            if ("CLOSED".equalsIgnoreCase(job.getObservationStatus())) return true;
            String ds = Objects.toString(job.getDeliveryStatus(), "");
            return ds.contains("已投") || ds.contains("已打招呼") || ds.contains("已沟通") || ds.contains("面试");
        } catch (Exception ignored) {
            return false;
        }
    }

    private String resolveJobTitle(String platform, Long jobId) {
        if (jobId == null) return "高匹配岗位";
        if (adapters != null) {
            try {
                CanonicalJob job = adapters.find(platform).map(a -> a.getJobById(jobId)).orElse(null);
                if (job != null && job.getJobName() != null && !job.getJobName().isBlank()) {
                    return job.getJobName().trim();
                }
            } catch (Exception ignored) {}
        }
        if ("boss".equals(platform)) {
            try {
                String name = store.db.queryForObject("SELECT job_name FROM boss_data WHERE id=?", String.class, jobId);
                if (name != null && !name.isBlank()) return name.trim();
            } catch (Exception ignored) {}
        }
        return "高匹配岗位";
    }

    private int countRecentJobs(String cutoff) {
        int sum = 0;
        for (String table : List.of("boss_data", "liepin_data", "job51_data", "zhilian_data", "gxrc_data", "wpin_data", "soe_data")) {
            sum += count("SELECT count(*) FROM " + table + " WHERE first_seen_at>=?", cutoff);
        }
        return sum;
    }

    private int count(String sql, Object... args) {
        try {
            Integer c = store.db.queryForObject(sql, Integer.class, args);
            return c != null ? c : 0;
        } catch (Exception ignored) {
            return 0;
        }
    }

    private String queryFirstString(String sql, Object... args) {
        try {
            List<String> rows = store.db.query(sql, (rs, i) -> rs.getString(1), args);
            if (!rows.isEmpty() && rows.getFirst() != null) {
                return rows.getFirst().trim();
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static String timeGreeting() {
        int hour = LocalTime.now().getHour();
        if (hour < 6) return "夜深了";
        if (hour < 12) return "上午好";
        if (hour < 14) return "中午好";
        if (hour < 19) return "下午好";
        return "晚上好";
    }
}
