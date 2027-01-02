package com.zeqi.application.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.career.AgentCoreContextProvider;
import com.zeqi.application.career.CareerFactSelectorService;
import com.zeqi.application.scoring.dto.M3DecisionModels;
import com.zeqi.application.scoring.dto.Phase3Models;
import com.zeqi.application.scoring.dto.ResumeModels;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.entity.UserResumeEntity;
import com.zeqi.application.scoring.service.AiDeepAnalysisService;
import com.zeqi.application.scoring.service.CompanyResearchService;
import com.zeqi.application.scoring.service.JobFeedbackService;
import com.zeqi.application.scoring.service.JobIntelService;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.scoring.service.ResumeTailorService;
import com.zeqi.application.scoring.service.UserResumeService;
import com.zeqi.application.toolfacade.ToolExecutionContext;
import com.zeqi.application.toolfacade.ZeQiToolFacade;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

import static com.zeqi.application.agent.AgentModels.*;

/**
 * M4 参谋受控工具注册表（严格三级授权：L1 自动只读 / L2 显式意图预览写入 / L3 仅拉起人工操作界面）。
 * 绝不盲目暴露 MCP 全量工具，永不直接触碰 Playwright DOM 或静默外发投递。
 */
@Slf4j
@Service
public class AgentToolRegistry {

    public static final String TOOL_LIST_JOBS = "list_recommended_jobs";
    public static final String TOOL_GET_JOB_DETAIL = "get_job_detail";
    public static final String TOOL_COMPANY_RESEARCH = "get_company_research";
    public static final String TOOL_INTERVIEW_BRIEF = "prepare_interview_brief";
    public static final String TOOL_FUNNEL_REVIEW = "get_funnel_review";
    public static final String TOOL_GET_RESUME_AND_FACTS = "get_resume_and_facts";
    public static final String TOOL_LIST_TRACKS_STATUS = "list_tracks_and_status";
    public static final String TOOL_MARKET_INSIGHTS = "get_market_insights";
    public static final String TOOL_TAILOR_RESUME = "tailor_resume_for_job";
    public static final String TOOL_PROPOSE_MEMORY = "propose_career_memory";
    public static final String TOOL_PROPOSE_JOB_INTEL = "propose_job_intel";
    public static final String TOOL_OPEN_DELIVER_CONFIRM = "open_deliver_confirm";

    public record ToolSpec(String name, String label, AuthLevel authLevel, String description, JSONObject parametersSchema) {}
    public record ToolOutcome(boolean ok, String sanitizedOutput, List<AgentCard> cards, String error) {}

    private static final Pattern CLAUSE_SPLIT = Pattern.compile("[，,。；;！？!\\r\\n]+");
    /** 明确禁止改动整份简历/草稿的指令（全局最高优先级，排除“别改简历里的教育背景”这类局部约束）。 */
    private static final Pattern WHOLE_RESUME_FORBID_CLAUSE = Pattern.compile(
            "((先)?(不|别|勿|不要|不用|无需|不必|暂不|先不|先别|别帮我|不要帮我|不需要).{0,6}(改|优化|定制|重写|润色|生成|更新|动|写进|融入).{0,4}(我的|这份|当前|原)?(简历|草稿)(?!里的|中的|的(?:教育|基本|学历|联系|个人))"
            + "|(我的|这份|当前)?(简历|草稿)(?!里的|中的).{0,4}(先)?(不|别|勿|不要|不用|无需|不必|暂不|先不|先别).{0,4}(改|优化|定制|重写|润色|生成|更新|动))"
    );
    private static final Pattern ADVISORY_OR_ORAL_ONLY_CLAUSE = Pattern.compile(
            "((怎么|如何|怎样|应该怎么|该怎么|能不能|要不要|是否需要|讲讲|说说|聊聊|分析一下|看看|看一下).{0,6}(改|优化|定制|重写|润色)"
            + "|(润色|改写|优化)成.{0,6}(口语|面试|自我介绍|回答|话术))"
    );
    private static final Pattern POSITIVE_TAILOR_CLAUSE = Pattern.compile(
            "(改.{0,6}简历|简历.{0,6}(改|优化|定制|润色|重写|调整|更新)"
            + "|定制.{0,6}简历|优化.{0,6}简历|重写.{0,6}简历|润色.{0,6}简历"
            + "|生成.{0,6}(定制|简历|草稿)|融入.{0,6}(简历|草稿)|写进.{0,6}(简历|草稿)|更新.{0,6}草稿"
            + "|(把|将).{0,18}(项目|经历|亮点|简介|描述).{0,10}(重写|改写|润色|优化|改一版|重写一版))"
    );
    private static final Pattern NEGATIVE_TAILOR_CLAUSE = Pattern.compile(
            "((先)?(不|别|勿|不要|不用|无需|不必|暂不|先不|先别|别帮我|不要帮我|不需要).{0,6}(改|优化|定制|重写|润色|生成|更新|动|写进|融入)"
            + "|(简历|草稿).{0,4}(先)?(不|别|勿|不要|不用|无需|不必|暂不|先不|先别).{0,4}(改|优化|定制|重写|润色|生成|更新|动))"
    );

    /**
     * 服务端轻量写入授权判定（整份禁改最高优先 + 分句正向判定）：
     * 1）任一分句明确要求“不要改简历/先别动草稿”时，即便携带快捷 sceneHint 也一律拦截；
     * 2）局部约束（如“不要改教育背景，把项目经历重写一版”）正常放行；纯咨询（如“我的简历应该怎么改”）不直接触发写草稿。
     */
    public static boolean isTailorIntentAuthorized(ChatRequest req) {
        if (req == null) return false;
        String msg = Objects.toString(req.message(), "").trim();
        if (!msg.isEmpty()) {
            for (String clause : CLAUSE_SPLIT.split(msg)) {
                String c = clause.trim();
                if (!c.isEmpty() && WHOLE_RESUME_FORBID_CLAUSE.matcher(c).find()) {
                    return false;
                }
            }
        }
        if ("TAILOR_RESUME".equalsIgnoreCase(Objects.toString(req.sceneHint(), "").trim())) return true;
        if (req.questionId() != null && !req.questionId().isBlank()) return true;
        if (msg.isEmpty()) return false;
        boolean hasPositive = false;
        for (String clause : CLAUSE_SPLIT.split(msg)) {
            String c = clause.trim();
            if (c.isEmpty()) continue;
            if (NEGATIVE_TAILOR_CLAUSE.matcher(c).find()) continue;
            if (ADVISORY_OR_ORAL_ONLY_CLAUSE.matcher(c).find()) continue;
            if (POSITIVE_TAILOR_CLAUSE.matcher(c).find()) hasPositive = true;
        }
        return hasPositive;
    }

    private static final ToolExecutionContext INTERNAL_READ_CTX =
            new ToolExecutionContext(ToolExecutionContext.CallerChannel.INTERNAL_AGENT, false, true);

    private final ObjectMapper json;
    private final ZeQiToolFacade toolFacade;
    private final UserResumeService userResumeService;
    private final ResumeTailorService resumeTailorService;
    private final JobTrackService jobTrackService;
    private final CareerFactSelectorService factSelector;
    private final AgentCoreContextProvider careerContext;
    private final AgentProposalService proposalService;
    private CompanyResearchService companyResearchService;
    private JobIntelService jobIntelService;
    private JobFeedbackService jobFeedbackService;
    private AgentStore agentStore;

    private final Map<String, ToolSpec> specs = new LinkedHashMap<>();

    @Autowired
    public AgentToolRegistry(
            ObjectMapper json,
            @Autowired(required = false) ZeQiToolFacade toolFacade,
            @Autowired(required = false) UserResumeService userResumeService,
            @Autowired(required = false) ResumeTailorService resumeTailorService,
            @Autowired(required = false) JobTrackService jobTrackService,
            @Autowired(required = false) CareerFactSelectorService factSelector,
            @Autowired(required = false) AgentCoreContextProvider careerContext,
            @Autowired(required = false) AgentProposalService proposalService
    ) {
        this.json = json;
        this.toolFacade = toolFacade;
        this.userResumeService = userResumeService;
        this.resumeTailorService = resumeTailorService;
        this.jobTrackService = jobTrackService;
        this.factSelector = factSelector;
        this.careerContext = careerContext;
        this.proposalService = proposalService;
        registerSpecs();
    }

    @Autowired(required = false)
    public void setCompanyResearchService(CompanyResearchService companyResearchService) {
        this.companyResearchService = companyResearchService;
    }

    @Autowired(required = false)
    public void setJobIntelService(JobIntelService jobIntelService) {
        this.jobIntelService = jobIntelService;
    }

    @Autowired(required = false)
    public void setJobFeedbackService(JobFeedbackService jobFeedbackService) {
        this.jobFeedbackService = jobFeedbackService;
    }

    @Autowired(required = false)
    public void setAgentStore(AgentStore agentStore) {
        this.agentStore = agentStore;
    }

    private void registerSpecs() {
        register(TOOL_LIST_JOBS, "检索本地岗位库", AuthLevel.L1_AUTO_READ,
                "按评分或时间检索用户本机已采集的岗位列表，用于推荐最值得投递的岗位或筛选方向。",
                schema(Map.of(
                        "keyword", prop("string", "岗位或技能关键词（可选）"),
                        "platform", prop("string", "平台代码 boss/liepin/zhilian/51job/soe/wpin/gxrc 或 all"),
                        "trackId", prop("integer", "求职方向 ID（可选）"),
                        "minGrade", prop("string", "最低评级 S/A/B（可选）"),
                        "limit", prop("integer", "返回条数 1~10，默认 6")
                )));
        register(TOOL_GET_JOB_DETAIL, "读取岗位详情与研判", AuthLevel.L1_AUTO_READ,
                "读取单个本地岗位的完整 JD、已有评分、公司背调摘要与风险信号。",
                schema(Map.of(
                        "platform", prop("string", "平台代码，如 boss"),
                        "jobId", prop("integer", "岗位 ID"),
                        "jobRef", prop("string", "可选 jobRef，如 boss:123")
                )));
        register(TOOL_COMPANY_RESEARCH, "查询公司背调缓存与本地岗位足迹", AuthLevel.L1_AUTO_READ,
                "只读查询本机已缓存的公司背调证据、风险红旗、人工备注、该岗位已有一手情报及该公司在本机各平台的在招岗位。绝不自动触发外部联网搜索；若无缓存必须诚实告知缺少依据。",
                schema(Map.of(
                        "companyName", prop("string", "公司名称（可选；若已绑定岗位会自动取该岗公司名）"),
                        "platform", prop("string", "平台代码，如 boss（可选）"),
                        "jobId", prop("integer", "本地岗位 ID（可选）"),
                        "industry", prop("string", "行业提示（可选）"),
                        "city", prop("string", "城市提示（可选）")
                )));
        register(TOOL_INTERVIEW_BRIEF, "整理岗位面试准备资料", AuthLevel.L1_AUTO_READ,
                "聚合目标岗位 JD、对应场次（一面专业/技术面、二面主管/总监面、三面老板面、HR面或通用总览）的已有 Stage 2 面试攻略缓存、用户脱敏原始简历、最相关的已确认补充经历与该岗位一手情报，用于生成贴合本轮面试官视角的追问、证据缺口与反问清单。",
                schema(Map.of(
                        "platform", prop("string", "平台代码，如 boss（可选，默认使用当前关联岗位）"),
                        "jobId", prop("integer", "本地岗位 ID（可选，默认使用当前关联岗位）"),
                        "trackId", prop("integer", "求职方向 ID（可选）"),
                        "roundType", prop("string", "目标面试场次（可选）：GENERAL / ROUND_1 / ROUND_2 / ROUND_3_BOSS / HR")
                )));
        register(TOOL_FUNNEL_REVIEW, "汇总四阶段求职复盘数据", AuthLevel.L1_AUTO_READ,
                "严格区分「找岗筛选（用户主动忽略/拉黑原因）」「投递与沉默」「沟通推进」「面试与简历版本观察」四段本地数据，绝不把用户主动忽略混同为企业拒绝。",
                schema(Map.of(
                        "trackId", prop("integer", "求职方向 ID（可选）"),
                        "days", prop("integer", "统计天数，默认 30")
                )));
        register(TOOL_GET_RESUME_AND_FACTS, "读取脱敏简历与已确认经历", AuthLevel.L1_AUTO_READ,
                "读取用户当前活跃原始简历（强制脱敏）及相关的已确认职业经历素材与职业画像。",
                schema(Map.of(
                        "resumeId", prop("integer", "指定简历 ID（可选，优先读取原始简历）"),
                        "trackId", prop("integer", "求职方向 ID（可选）"),
                        "targetJobHint", prop("string", "目标岗位关键词，用于匹配相关补充经历（可选）")
                )));
        register(TOOL_LIST_TRACKS_STATUS, "查看求职方向与近期进展", AuthLevel.L1_AUTO_READ,
                "查看用户的求职方向列表、投递漏斗、待回复会话与面试日程。",
                schema(Map.of()));
        register(TOOL_MARKET_INSIGHTS, "查询本地市场行情", AuthLevel.L1_AUTO_READ,
                "汇总本地已采集岗位的薪资分位（P25/中位/P75）与高频技能需求。",
                schema(Map.of(
                        "city", prop("string", "城市名（可选）"),
                        "keyword", prop("string", "岗位方向或关键词（可选）")
                )));
        register(TOOL_TAILOR_RESUME, "生成岗位定制简历草稿", AuthLevel.L2_EXPLICIT_WRITE,
                "仅当用户明确要求针对某岗位改简历/优化简历，或回答先前追问以更新草稿时调用。生成未采纳的候选定制稿（绝不直接覆盖已定稿或自动投递）并返回改动摘要与追问。",
                schema(Map.of(
                        "platform", prop("string", "目标岗位平台，如 boss（本地岗位必填）"),
                        "jobId", prop("integer", "目标本地岗位 ID（本地岗位必填）"),
                        "trackId", prop("integer", "求职方向 ID（可选）"),
                        "resumeId", prop("integer", "指定原始简历 ID（可选，默认使用活跃原始简历）"),
                        "workspaceId", prop("integer", "已有定制草稿 ID（回答追问更新同一草稿时传入）"),
                        "questionId", prop("string", "正在回答的追问 ID（回答追问更新草稿时传入）"),
                        "answer", prop("string", "用户补充的真实经历回答内容（不超过 400 字）"),
                        "userFocusNote", prop("string", "用户特别强调的侧重点或补充说明（可选）")
                )));
        register(TOOL_PROPOSE_MEMORY, "提议记住真实经历或偏好", AuthLevel.L2_EXPLICIT_WRITE,
                "当用户在对话中主动提到简历里没写的新增真实经历、量化成果或明确求职底线/偏好时调用。仅生成待用户确认的提案卡片，绝不静默写库。",
                schema(Map.of(
                        "isCareerFact", prop("boolean", "true 表示真实做过的职业经历/成果；false 表示求职偏好、顾虑或复盘"),
                        "title", prop("string", "简短标题（不超过 30 字）"),
                        "content", prop("string", "客观还原用户原话的真实事实或偏好，绝不夸大或编造（不超过 300 字）"),
                        "experienceAnchor", prop("string", "所属公司或职位（可选，仅真实经历填写）"),
                        "reuseScope", prop("string", "ALL_RELATED | TRACK_ONLY | PERSONAL_ONLY，默认 ALL_RELATED")
                )));
        register(TOOL_PROPOSE_JOB_INTEL, "提议记入岗位一手情报", AuthLevel.L2_EXPLICIT_WRITE,
                "当用户在具体岗位对话中透露了来自 HR 沟通、面试官反馈或 Offer 条款的一手事实（如大小周、试用期折薪、年终月数、汇报对象、团队人数等）时调用。仅生成待用户逐项确认的提案卡片，绝不静默入库或自动重评。",
                schema(Map.of(
                        "platform", prop("string", "平台代码，如 boss（可选，默认当前绑定岗位）"),
                        "jobId", prop("integer", "本地岗位 ID（可选，默认当前绑定岗位）"),
                        "sourceType", prop("string", "HR_CHAT | INTERVIEW_ROUND_1 | INTERVIEW_ROUND_2 | INTERVIEW_ROUND_3 | INTERVIEW_HR | OFFER_TERMS | USER_INVESTIGATION"),
                        "title", prop("string", "简短标题，如 HR 沟通薪资与作息"),
                        "summary", prop("string", "客观精炼总结，不超过 260 字"),
                        "items", prop("array", "逐条结构化候选事实数组，每项含 {label, fieldKey, value, certainty: CONFIRMED|TYPICAL|UNCERTAIN}")
                )));
        register(TOOL_OPEN_DELIVER_CONFIRM, "拉起人工投递确认", AuthLevel.L3_UI_HANDOFF,
                "当用户明确表示准备投递某个本地岗位时，仅返回前端拉起人工确认弹窗的卡片，绝不自动发送消息。",
                schema(Map.of(
                        "platform", prop("string", "平台代码，如 boss"),
                        "jobId", prop("integer", "本地岗位 ID")
                )));
    }

    private void register(String name, String label, AuthLevel level, String desc, JSONObject params) {
        specs.put(name, new ToolSpec(name, label, level, desc, params));
    }

    public ToolSpec spec(String name) {
        return specs.get(name);
    }

    public Collection<ToolSpec> allSpecs() {
        return specs.values();
    }

    public JSONArray openAiToolsSchema() {
        return openAiToolsSchema(true);
    }

    public JSONArray openAiToolsSchema(boolean allowTailor) {
        JSONArray arr = new JSONArray();
        for (ToolSpec s : specs.values()) {
            if (!allowTailor && TOOL_TAILOR_RESUME.equals(s.name())) continue;
            arr.put(new JSONObject()
                    .put("type", "function")
                    .put("function", new JSONObject()
                            .put("name", s.name())
                            .put("description", s.description())
                            .put("parameters", s.parametersSchema())));
        }
        return arr;
    }

    public String jsonPlanToolsDescription() {
        return jsonPlanToolsDescription(true);
    }

    public String jsonPlanToolsDescription(boolean allowTailor) {
        StringBuilder sb = new StringBuilder();
        for (ToolSpec s : specs.values()) {
            if (!allowTailor && TOOL_TAILOR_RESUME.equals(s.name())) continue;
            sb.append("- ").append(s.name()).append(" [").append(s.authLevel().name()).append("]: ")
                    .append(s.description()).append(" 参数: ").append(s.parametersSchema().optJSONObject("properties")).append("\n");
        }
        return sb.toString();
    }

    public ToolOutcome execute(String sessionId, String toolName, JSONObject args, ChatRequest ctxReq) {
        ToolSpec spec = specs.get(toolName);
        if (spec == null) {
            return new ToolOutcome(false, "{\"error\":\"未授权或不存在的工具\"}", List.of(), "未授权工具: " + toolName);
        }
        JSONObject safeArgs = args != null ? args : new JSONObject();
        try {
            return switch (toolName) {
                case TOOL_LIST_JOBS -> runListJobs(safeArgs, ctxReq);
                case TOOL_GET_JOB_DETAIL -> runGetJobDetail(safeArgs, ctxReq);
                case TOOL_COMPANY_RESEARCH -> runCompanyResearch(safeArgs, ctxReq);
                case TOOL_INTERVIEW_BRIEF -> runInterviewBrief(safeArgs, ctxReq);
                case TOOL_FUNNEL_REVIEW -> runFunnelReview(safeArgs, ctxReq);
                case TOOL_GET_RESUME_AND_FACTS -> runGetResumeAndFacts(safeArgs, ctxReq);
                case TOOL_LIST_TRACKS_STATUS -> runListTracksAndStatus();
                case TOOL_MARKET_INSIGHTS -> runMarketInsights(safeArgs);
                case TOOL_TAILOR_RESUME -> runTailorResume(safeArgs, ctxReq);
                case TOOL_PROPOSE_MEMORY -> runProposeMemory(sessionId, safeArgs, ctxReq);
                case TOOL_PROPOSE_JOB_INTEL -> runProposeJobIntel(sessionId, safeArgs, ctxReq);
                case TOOL_OPEN_DELIVER_CONFIRM -> runOpenDeliverConfirm(safeArgs, ctxReq);
                default -> new ToolOutcome(false, "{\"error\":\"未知工具\"}", List.of(), "未知工具");
            };
        } catch (Exception e) {
            log.warn("参谋工具 {} 执行失败: {}", toolName, e.getMessage());
            String msg = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(e.getMessage()), 180);
            if (msg.isBlank()) msg = "工具暂时不可用";
            return new ToolOutcome(false, new JSONObject().put("error", msg).toString(), List.of(), msg);
        }
    }

    private ToolOutcome runListJobs(JSONObject args, ChatRequest ctxReq) throws Exception {
        if (toolFacade == null) return new ToolOutcome(false, "{\"error\":\"岗位库服务未就绪\"}", List.of(), "岗位库未就绪");
        Long trackId = preferUserLong(ctxReq != null ? ctxReq.trackId() : null, args, "trackId");
        String platform = preferUserStr(ctxReq != null ? ctxReq.platform() : null, args, "platform");
        String minGrade = optStr(args, "minGrade", null);
        String keyword = optStr(args, "keyword", null);
        int limit = Math.max(1, Math.min(10, args.optInt("limit", 6)));

        Map<String, Object> res = toolFacade.listJobs(trackId, platform, minGrade, "ACTIVE", keyword, null, "score", limit, 0);
        Object topTrackId = res.get("trackId");
        List<AgentCard> cards = new ArrayList<>();
        Object rawItems = res.get("items");
        if (rawItems instanceof List<?> list && !list.isEmpty()) {
            List<Map<String, Object>> compact = new ArrayList<>();
            for (int i = 0; i < Math.min(5, list.size()); i++) {
                if (list.get(i) instanceof Map<?, ?> m) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("platform", m.get("platform"));
                    row.put("platformLabel", m.get("platformLabel"));
                    row.put("jobId", m.get("jobId"));
                    row.put("jobRef", m.get("jobRef"));
                    row.put("trackId", m.get("trackId") != null ? m.get("trackId") : topTrackId);
                    row.put("title", m.get("title"));
                    row.put("company", m.get("company"));
                    row.put("salary", m.get("salary"));
                    row.put("location", m.get("location"));
                    row.put("grade", m.get("grade"));
                    row.put("totalScore", m.get("totalScore"));
                    Object risks = m.get("vetoReasons") != null ? m.get("vetoReasons") : m.get("riskFlags");
                    row.put("riskFlags", risks);
                    compact.add(row);
                }
            }
            if (!compact.isEmpty()) {
                cards.add(new AgentCard("JOB_RECOMMENDATIONS", Map.of("items", compact, "total", res.getOrDefault("total", compact.size()))));
            }
        }
        String sanitized = AgentEgressSanitizer.wrapUntrustedData("本地岗位列表", json.writeValueAsString(res));
        return new ToolOutcome(true, sanitized, cards, null);
    }

    private ToolOutcome runGetJobDetail(JSONObject args, ChatRequest ctxReq) throws Exception {
        if (toolFacade == null) return new ToolOutcome(false, "{\"error\":\"岗位库服务未就绪\"}", List.of(), "岗位库未就绪");
        String jobRef = optStr(args, "jobRef", null);
        String platform = optStr(args, "platform", ctxReq != null ? ctxReq.platform() : null);
        Long jobId = optLong(args, "jobId", ctxReq != null ? ctxReq.jobId() : null);
        Long trackId = preferUserLong(ctxReq != null ? ctxReq.trackId() : null, args, "trackId");
        Map<String, Object> detail = toolFacade.getJobDetail(jobRef, platform, jobId, null, trackId, INTERNAL_READ_CTX);
        Map<String, Object> compact = compactJobDetailForAgent(detail);
        String sanitized = AgentEgressSanitizer.wrapUntrustedData("岗位详情与背调", json.writeValueAsString(compact));
        return new ToolOutcome(true, sanitized, List.of(), null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compactJobDetailForAgent(Map<String, Object> detail) {
        if (detail == null) return Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : List.of("jobRef", "platform", "platformLabel", "jobId", "jobKey", "trackId",
                "job", "unknownDimensionCount", "coverageRatio", "mergedStructuredFacts",
                "tracker", "starred", "starNote", "existingResumeAdvice")) {
            if (detail.get(key) != null) out.put(key, detail.get(key));
        }
        if (detail.get("jobDescription") instanceof String jd && !jd.isBlank()) {
            out.put("jobDescription", AgentEgressSanitizer.clip(jd, 2200));
        }
        // 已有 AI 深度研判时优先保留 AI 研判，避免同时塞入两份完整 10 维对象触发预算压缩
        if (detail.get("aiDeepEvaluation") != null) {
            out.put("aiDeepEvaluation", detail.get("aiDeepEvaluation"));
        } else if (detail.get("preScreenEvaluation") != null) {
            out.put("preScreenEvaluation", detail.get("preScreenEvaluation"));
        }
        if (detail.get("companyResearch") instanceof Map<?, ?> crRaw) {
            Map<String, Object> cr = new LinkedHashMap<>();
            for (String k : List.of("companyName", "legalEntityName", "updatedAt", "snapshot")) {
                if (crRaw.get(k) != null) cr.put(k, crRaw.get(k));
            }
            if (crRaw.get("redFlags") instanceof List<?> flags && !flags.isEmpty()) {
                cr.put("redFlags", flags.stream().limit(5).toList());
            }
            if (crRaw.get("userNotes") instanceof String notes && !notes.isBlank()) {
                cr.put("userNotes", AgentEgressSanitizer.clip(notes, 450));
            }
            out.put("companyResearch", cr);
        }
        if (detail.get("intelLogs") instanceof List<?> rawLogs && !rawLogs.isEmpty()) {
            List<Map<String, Object>> selected = new ArrayList<>();
            int budgetUsed = 0;
            for (int i = rawLogs.size() - 1; i >= 0 && selected.size() < 5; i--) {
                if (!(rawLogs.get(i) instanceof Map<?, ?> m)) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                for (String k : List.of("id", "sourceType", "sourceTypeLabel", "createdAt", "structuredFacts")) {
                    if (m.get(k) != null) item.put(k, m.get(k));
                }
                String title = AgentEgressSanitizer.clip(Objects.toString(m.get("title"), ""), 80);
                String content = AgentEgressSanitizer.clip(Objects.toString(m.get("content"), ""), 320);
                int len = title.length() + content.length() + 40;
                if (!selected.isEmpty() && budgetUsed + len > 1200) break;
                item.put("title", title);
                item.put("content", content);
                selected.add(item);
                budgetUsed += len;
            }
            Collections.reverse(selected);
            out.put("intelLogs", selected);
        }
        if (detail.get("changeHistory") instanceof List<?> changes && !changes.isEmpty()) {
            out.put("changeHistory", changes.stream().limit(5).toList());
        }
        return out;
    }

    private ToolOutcome runCompanyResearch(JSONObject args, ChatRequest ctxReq) throws Exception {
        Long pinnedJobId = ctxReq != null && ctxReq.jobId() != null && ctxReq.jobId() > 0 ? ctxReq.jobId() : null;
        String platform = pinnedJobId != null
                ? preferUserStr(ctxReq.platform(), args, "platform")
                : optStr(args, "platform", ctxReq != null ? ctxReq.platform() : null);
        Long jobId = preferUserLong(pinnedJobId, args, "jobId");
        Long trackId = preferUserLong(ctxReq != null ? ctxReq.trackId() : null, args, "trackId");
        String companyName = preferUserStr(ctxReq != null ? ctxReq.companyName() : null, args, "companyName");
        String industry = preferUserStr(ctxReq != null ? ctxReq.industry() : null, args, "industry");
        String city = preferUserStr(ctxReq != null ? ctxReq.city() : null, args, "city");
        if (industry == null) industry = "";
        if (city == null) city = "";
        String jobKey = null;
        String jobUrl = null;

        // 优先从当前绑定岗位提取准确的公司名、行业、城市和 jobKey，避免按模糊名称串查子公司
        if (toolFacade != null && jobId != null && jobId > 0) {
            try {
                Map<String, Object> det = toolFacade.getJobDetail(null, platform, jobId, null,
                        trackId, INTERNAL_READ_CTX);
                if (det.get("job") instanceof Map<?, ?> j) {
                    if (companyName == null || companyName.isBlank()) {
                        companyName = Objects.toString(j.get("company"), "").trim();
                    }
                    if (industry == null || industry.isBlank()) {
                        industry = Objects.toString(j.get("industry"), "").trim();
                    }
                    if (city == null || city.isBlank()) {
                        city = Objects.toString(j.get("location"), "").trim();
                    }
                    String rawUrl = Objects.toString(j.get("jobUrl"), "").trim();
                    if (!rawUrl.isEmpty()) jobUrl = rawUrl;
                }
                if (det.get("jobKey") instanceof String jk && !jk.isBlank()) {
                    jobKey = jk;
                }
                if ((trackId == null || trackId <= 0) && det.get("trackId") instanceof Number tn && tn.longValue() > 0) {
                    trackId = tn.longValue();
                }
            } catch (Exception ignored) {}
        }

        if (companyName == null || companyName.isBlank()) {
            return new ToolOutcome(false, "{\"error\":\"请先指明要查询的公司名称或关联一个本地岗位\"}", List.of(), "缺少公司名称");
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("companyName", companyName);
        boolean hasCachedResearch = false;
        boolean cacheExpired = false;
        boolean searchConfigured = false;
        boolean zhilianCardSupported = false;
        String updatedAt = null;
        List<Map<String, Object>> redFlagSummary = new ArrayList<>();
        boolean hasUserNotes = false;
        Map<String, Object> cacheBlock = null;
        String cachedResearchNotice = null;

        if (companyResearchService != null) {
            try {
                String normPlatform = platform != null && !platform.isBlank() ? ScoringModels.normalizePlatform(platform) : null;
                CompanyResearchService.CachedCompanyResearch cached =
                        (ScoringModels.PLATFORM_ZHILIAN.equals(normPlatform) && (jobKey != null || jobUrl != null))
                                ? companyResearchService.getCachedCompanyResearch(
                                        companyName, industry, city,
                                        new CompanyResearchService.PlatformCardHint(normPlatform, null, jobKey, jobUrl))
                                : companyResearchService.getCachedCompanyResearch(companyName, industry, city);
                hasCachedResearch = cached.hasCachedResearch();
                cacheExpired = cached.cacheExpired();
                searchConfigured = cached.searchConfigured();
                zhilianCardSupported = cached.zhilianCardSupported();
                updatedAt = cached.updatedAt() != null ? cached.updatedAt().toString() : null;
                hasUserNotes = cached.userNotes() != null && !cached.userNotes().isBlank();

                cacheBlock = new LinkedHashMap<>();
                cacheBlock.put("hasCachedResearch", hasCachedResearch);
                cacheBlock.put("cacheExpired", cacheExpired);
                cacheBlock.put("updatedAt", updatedAt);
                if (cached.snapshot() != null) {
                    Map<String, Object> snap = new LinkedHashMap<>();
                    snap.put("legalEntityName", cached.snapshot().getLegalEntityName());
                    snap.put("businessSummary", cached.snapshot().getBusinessSummary());
                    snap.put("industry", cached.snapshot().getIndustry());
                    snap.put("fundingAndScale", cached.snapshot().getFundingAndScale());
                    snap.put("reputationSummary", cached.snapshot().getReputationSummary());
                    cacheBlock.put("snapshot", snap);
                }
                if (cached.evidences() != null && !cached.evidences().isEmpty()) {
                    cacheBlock.put("evidences", cached.evidences().stream().limit(6).map(ev -> Map.of(
                            "sourceName", Objects.toString(ev.getSourceName(), ""),
                            "verified", ev.isVerified(),
                            "title", Objects.toString(ev.getTitle(), ""),
                            "snippet", AgentEgressSanitizer.clip(Objects.toString(ev.getSnippet(), ""), 180)
                    )).toList());
                }
                if (cached.redFlags() != null && !cached.redFlags().isEmpty()) {
                    for (var rf : cached.redFlags()) {
                        if (redFlagSummary.size() >= 6) break;
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("severity", Objects.toString(rf.getSeverity(), "MEDIUM"));
                        item.put("title", Objects.toString(rf.getTitle(), ""));
                        item.put("detail", AgentEgressSanitizer.clip(Objects.toString(rf.getDetail(), ""), 180));
                        redFlagSummary.add(item);
                    }
                    cacheBlock.put("redFlags", redFlagSummary);
                }
                if (hasUserNotes) {
                    cacheBlock.put("userNotes", AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(cached.userNotes()), 400));
                }
            } catch (Exception e) {
                cachedResearchNotice = "暂未查到该公司的背调缓存";
            }
        }

        // 统计本机 7 平台同社在招岗位（按 company 字段精确过滤而非 keyword，避免他司 JD 提及名企挤出真岗位；全量统计总数，详情保留前 6 条）
        List<Map<String, Object>> localJobs = new ArrayList<>();
        int matchedTotalCount = 0;
        if (toolFacade != null) {
            try {
                String canonicalTarget = CompanyResearchService.canonicalEntityNameForCacheShare(companyName);
                // 优先用去法定后缀后的归一化主体名检索，避免“青禾商业有限公司”漏掉 Boss 简称“青禾商业”；下文再做严格主体比对防串别家
                String companyQuery = !canonicalTarget.isEmpty() ? canonicalTarget : companyName;
                Map<String, Object> res = toolFacade.listJobs(null, "all", null, "ACTIVE", null, companyQuery, "score", 50, 0);
                if (res.get("items") instanceof List<?> list) {
                    for (Object o : list) {
                        if (!(o instanceof Map<?, ?> m)) continue;
                        String itemCompany = Objects.toString(m.get("company"), "").trim();
                        if (itemCompany.isEmpty()) continue;
                        String canonicalItem = CompanyResearchService.canonicalEntityNameForCacheShare(itemCompany);
                        boolean exactMatch = itemCompany.equalsIgnoreCase(companyName)
                                || (!canonicalTarget.isEmpty() && canonicalTarget.equals(canonicalItem));
                        if (!exactMatch) continue;
                        matchedTotalCount++;
                        if (localJobs.size() < 6) {
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("platform", m.get("platform"));
                            row.put("platformLabel", m.get("platformLabel"));
                            row.put("jobId", m.get("jobId"));
                            row.put("title", m.get("title"));
                            row.put("salary", m.get("salary"));
                            row.put("location", m.get("location"));
                            row.put("grade", m.get("grade"));
                            localJobs.add(row);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }

        // 补充该岗位已有的一手情报日志（按最新优先取最多 5 条、总预算 1200 字，防止超长记录挤占 JSON 预算）
        List<Map<String, Object>> confirmedIntel = new ArrayList<>();
        if (jobIntelService != null && platform != null && jobKey != null && !jobKey.isBlank()) {
            try {
                List<M3DecisionModels.JobIntelLogDto> logs = jobIntelService.listIntelLogs(platform, jobKey);
                confirmedIntel = selectRecentIntelForAgent(logs, 5, 260, 1200);
            } catch (Exception ignored) {}
        }

        // 缺失证据提示置前，确保不会被靠后的列表项挤压
        if (!hasCachedResearch && localJobs.isEmpty() && confirmedIntel.isEmpty() && !hasUserNotes) {
            out.put("missingEvidenceNotice",
                    "本机暂无该公司的联网背调缓存、本地在招岗位或一手情报记录。严禁凭猜测评价该公司是否靠谱，请诚实告知用户并提示可直接点击下方卡片「一键联网背调」立即发起查询。");
        } else if (!hasCachedResearch) {
            out.put("missingEvidenceNotice",
                    "本机尚未缓存该公司的联网公开背调证据，仅查到本机在招岗位或个人笔记；未核实的风险与口碑维度必须明确说明「暂缺背调证据」，严禁编造，可提示点击下方卡片一键联网背调。");
        }
        if (cacheBlock != null) out.put("cachedResearch", cacheBlock);
        if (cachedResearchNotice != null) out.put("cachedResearchNotice", cachedResearchNotice);
        out.put("localCompanyJobsTotal", matchedTotalCount);
        out.put("localCompanyJobs", localJobs);
        out.put("confirmedJobIntel", confirmedIntel);

        Map<String, Object> cardPayload = new LinkedHashMap<>();
        cardPayload.put("companyName", companyName);
        if (!industry.isBlank()) cardPayload.put("industry", industry);
        if (!city.isBlank()) cardPayload.put("city", city);
        if (platform != null && !platform.isBlank()) cardPayload.put("platform", ScoringModels.normalizePlatform(platform));
        if (jobId != null && jobId > 0) cardPayload.put("jobId", jobId);
        if (trackId != null && trackId > 0) cardPayload.put("trackId", trackId);
        cardPayload.put("hasCachedResearch", hasCachedResearch);
        cardPayload.put("cacheExpired", cacheExpired);
        cardPayload.put("searchConfigured", searchConfigured);
        cardPayload.put("zhilianCardSupported", zhilianCardSupported);
        cardPayload.put("updatedAt", updatedAt);
        cardPayload.put("redFlagCount", redFlagSummary.size());
        cardPayload.put("redFlagTitles", redFlagSummary.stream().map(m -> Objects.toString(m.get("title"), "")).filter(s -> !s.isBlank()).limit(3).toList());
        cardPayload.put("hasUserNotes", hasUserNotes);
        cardPayload.put("localJobsCount", matchedTotalCount);
        cardPayload.put("exploreHref", "/explore?tab=company&company=" + java.net.URLEncoder.encode(companyName, java.nio.charset.StandardCharsets.UTF_8));

        String sanitized = AgentEgressSanitizer.wrapUntrustedData("公司背调缓存与本地足迹", json.writeValueAsString(out));
        return new ToolOutcome(true, sanitized, List.of(new AgentCard("COMPANY_BRIEF", cardPayload)), null);
    }

    /** C3: 面试准备聚合工具——优先复用已有未过期的 Stage 2 面试攻略，避免重复烧模型，并锚定用户真实补充经历。 */
    private ToolOutcome runInterviewBrief(JSONObject args, ChatRequest ctxReq) throws Exception {
        Long pinnedJobId = ctxReq != null && ctxReq.jobId() != null && ctxReq.jobId() > 0 ? ctxReq.jobId() : null;
        String platform = pinnedJobId != null
                ? preferUserStr(ctxReq.platform(), args, "platform")
                : optStr(args, "platform", ctxReq != null ? ctxReq.platform() : null);
        Long jobId = preferUserLong(pinnedJobId, args, "jobId");
        Long trackId = preferUserLong(ctxReq != null ? ctxReq.trackId() : null, args, "trackId");
        Long explicitResumeId = preferUserLong(ctxReq != null ? ctxReq.resumeId() : null, args, "resumeId");

        String explicitRoundArg = optStr(args, "roundType", null);
        String trackerInterviewRound = null;
        Map<String, Object> out = new LinkedHashMap<>();
        String targetJobHint = ctxReq != null ? Objects.toString(ctxReq.message(), "") : "";

        // 若未指定岗位，尝试自动取最近安排的面试岗位（按 track_id 隔离，并带出该记录所属方向避免后续读错攻略）
        if ((jobId == null || jobId <= 0) && agentStore != null) {
            try {
                boolean hasTrack = trackId != null && trackId > 0;
                List<Map<String, Object>> rows = hasTrack
                        ? agentStore.db.queryForList("""
                                SELECT platform, source_row_id, track_id, company_name, job_name, interview_round, next_action_at
                                FROM job_application_tracker
                                WHERE removed_at IS NULL AND stage IN ('INTERVIEW_SCHEDULED','INTERVIEWING') AND track_id = ?
                                ORDER BY coalesce(next_action_at, updated_at) ASC LIMIT 1
                                """, trackId)
                        : agentStore.db.queryForList("""
                                SELECT platform, source_row_id, track_id, company_name, job_name, interview_round, next_action_at
                                FROM job_application_tracker
                                WHERE removed_at IS NULL AND stage IN ('INTERVIEW_SCHEDULED','INTERVIEWING')
                                ORDER BY coalesce(next_action_at, updated_at) ASC LIMIT 1
                                """);
                if (!rows.isEmpty()) {
                    var r = rows.getFirst();
                    platform = Objects.toString(r.get("platform"), "boss");
                    if (r.get("source_row_id") instanceof Number n) jobId = n.longValue();
                    if ((trackId == null || trackId <= 0) && r.get("track_id") instanceof Number tn && tn.longValue() > 0) {
                        trackId = tn.longValue();
                    }
                    trackerInterviewRound = Objects.toString(r.get("interview_round"), "").trim();
                    Map<String, Object> matched = new LinkedHashMap<>();
                    matched.put("company", Objects.toString(r.get("company_name"), ""));
                    matched.put("jobName", Objects.toString(r.get("job_name"), ""));
                    if (!trackerInterviewRound.isBlank()) {
                        matched.put("interviewRound", AgentEgressSanitizer.sanitizeField(trackerInterviewRound));
                    }
                    matched.put("nextActionAt", Objects.toString(r.get("next_action_at"), ""));
                    out.put("autoMatchedUpcomingInterview", matched);
                }
            } catch (Exception ignored) {}
        }

        String jobKey = null;
        String resolvedCompanyName = ctxReq != null ? Objects.toString(ctxReq.companyName(), "").trim() : "";
        String resolvedJobTitle = "";
        Map<String, Object> compactJobDetail = null;
        if (toolFacade != null && jobId != null && jobId > 0) {
            try {
                Map<String, Object> det = toolFacade.getJobDetail(null, platform, jobId, null, trackId, INTERNAL_READ_CTX);
                compactJobDetail = new LinkedHashMap<>();
                for (String k : List.of("platform", "jobId", "jobKey", "trackId", "job", "mergedStructuredFacts")) {
                    if (det.containsKey(k) && det.get(k) != null) {
                        compactJobDetail.put(k, det.get(k));
                    }
                }
                if (det.get("jobDescription") instanceof String jd && !jd.isBlank()) {
                    compactJobDetail.put("jobDescription", AgentEgressSanitizer.clip(jd, 1100));
                }
                if (det.get("job") instanceof Map<?, ?> j) {
                    resolvedJobTitle = Objects.toString(j.get("title"), "").trim();
                    String comp = Objects.toString(j.get("company"), "").trim();
                    if (!comp.isBlank()) resolvedCompanyName = comp;
                    targetJobHint = resolvedJobTitle + " " + resolvedCompanyName
                            + " " + AgentEgressSanitizer.clip(Objects.toString(det.get("jobDescription"), ""), 800);
                }
                jobKey = Objects.toString(det.get("jobKey"), null);
                if ((trackId == null || trackId <= 0) && det.get("trackId") instanceof Number tn && tn.longValue() > 0) {
                    trackId = tn.longValue();
                }
            } catch (Exception ignored) {}
        }
        if ((resolvedCompanyName.isBlank() || resolvedJobTitle.isBlank()) && out.get("autoMatchedUpcomingInterview") instanceof Map<?, ?> matched) {
            if (resolvedCompanyName.isBlank()) resolvedCompanyName = Objects.toString(matched.get("company"), "").trim();
            if (resolvedJobTitle.isBlank()) resolvedJobTitle = Objects.toString(matched.get("jobName"), "").trim();
        }
        if ((trackId == null || trackId <= 0) && jobTrackService != null) {
            try {
                long resolvedDefault = jobTrackService.resolveTrackIdOrDefault(null);
                if (resolvedDefault > 0) trackId = resolvedDefault;
            } catch (Exception ignored) {}
        }
        if ((trackerInterviewRound == null || trackerInterviewRound.isBlank())
                && agentStore != null && platform != null && ((jobId != null && jobId > 0) || (jobKey != null && !jobKey.isBlank()))) {
            try {
                String normPlat = ScoringModels.normalizePlatform(platform);
                List<Map<String, Object>> trRows = (jobKey != null && !jobKey.isBlank())
                        ? agentStore.db.queryForList(
                                "SELECT interview_round FROM job_application_tracker WHERE removed_at IS NULL AND platform=? AND job_key=? ORDER BY updated_at DESC LIMIT 1",
                                normPlat, jobKey)
                        : agentStore.db.queryForList(
                                "SELECT interview_round FROM job_application_tracker WHERE removed_at IS NULL AND platform=? AND source_row_id=? ORDER BY updated_at DESC LIMIT 1",
                                normPlat, jobId);
                if (!trRows.isEmpty()) {
                    trackerInterviewRound = Objects.toString(trRows.getFirst().get("interview_round"), "").trim();
                }
            } catch (Exception ignored) {}
        }

        String targetRoundType = null;
        if (explicitRoundArg != null && !explicitRoundArg.isBlank()) {
            targetRoundType = Phase3Models.normalizeInterviewRoundType(explicitRoundArg);
        } else {
            String msgRound = Phase3Models.inferInterviewRoundType(ctxReq != null ? ctxReq.message() : null);
            targetRoundType = msgRound != null ? msgRound : Phase3Models.inferInterviewRoundType(trackerInterviewRound);
        }
        if (trackerInterviewRound != null && !trackerInterviewRound.isBlank()) {
            out.put("trackerInterviewRound", AgentEgressSanitizer.sanitizeField(trackerInterviewRound));
        }
        if (targetRoundType != null) {
            out.put("targetRoundType", targetRoundType);
            out.put("targetRoundLabel", Phase3Models.interviewRoundLabel(targetRoundType));
        }
        String roundFocusHint = targetRoundType != null
                ? "当前聚焦场次为「" + Phase3Models.interviewRoundLabel(targetRoundType) + "」，请务必按该场次面试官的真实考察视角组织重点，并承接 confirmedJobIntel 中前序轮次的一手实录，已问清的问题不要重复反问。"
                : "若用户未指定轮次，可先给通用备考重点，并顺手提示可按一面（专业/技术面）、二面（主管/总监面）、三面（老板面）或 HR 面分别演练。";
        out.put("guidance", roundFocusHint + " 请严格围绕以上真实简历、当前正在审阅的定制稿（如有）与已确认补充经历组织四部分内容：1）本轮最可能考察的核心能力与视角；2）结合本人真实经历的针对性深挖追问；3）当前简历与岗位要求之间的证据缺口；4）适合向本轮面试官/HR 核实的反问清单。若已有 existingInterviewPrep 请在其基础上补充聚焦，不空泛套话。");
        if (compactJobDetail != null) {
            out.put("jobDetail", compactJobDetail);
        }

        List<M3DecisionModels.JobIntelLogDto> currentIntelLogs = List.of();
        if (jobIntelService != null && platform != null && jobKey != null && !jobKey.isBlank()) {
            try {
                List<M3DecisionModels.JobIntelLogDto> fetched = jobIntelService.listIntelLogs(platform, jobKey);
                if (fetched != null) currentIntelLogs = fetched;
            } catch (Exception ignored) {}
        }

        // 优先把高价值的 Stage 2 面试攻略、已确认经历与一手情报放在 JSON 前段，防止超长 JD 挤掉攻略触发 8000 字截断；
        // 严格按 track_id 隔离，避免同一岗位在不同求职方向间串用面试攻略。
        boolean hasStage1Eval = false;
        boolean hasExactRoundPrep = false;
        boolean prepStale = false;
        boolean intelUpdatedAfterPrep = false;
        List<String> savedRoundKeys = new ArrayList<>();
        if (agentStore != null && platform != null && ((jobId != null && jobId > 0) || (jobKey != null && !jobKey.isBlank()))) {
            try {
                String normPlat = ScoringModels.normalizePlatform(platform);
                List<Map<String, Object>> evalRows;
                if (trackId != null && trackId > 0) {
                    if (jobKey != null && !jobKey.isBlank()) {
                        evalRows = agentStore.db.queryForList("""
                                SELECT interview_prep_json, interview_questions_json, analyzed_at, scoring_revision, updated_at
                                FROM job_evaluation
                                WHERE platform=? AND job_key=? AND track_id=? AND eval_stage='AI_DEEP' AND coalesce(stale_flag,0)=0
                                ORDER BY updated_at DESC LIMIT 1
                                """, normPlat, jobKey, trackId);
                    } else {
                        evalRows = agentStore.db.queryForList("""
                                SELECT interview_prep_json, interview_questions_json, analyzed_at, scoring_revision, updated_at
                                FROM job_evaluation
                                WHERE platform=? AND source_row_id=? AND track_id=? AND eval_stage='AI_DEEP' AND coalesce(stale_flag,0)=0
                                ORDER BY updated_at DESC LIMIT 1
                                """, normPlat, jobId, trackId);
                    }
                } else {
                    evalRows = agentStore.db.queryForList("""
                            SELECT interview_prep_json, interview_questions_json, analyzed_at, scoring_revision, updated_at
                            FROM job_evaluation
                            WHERE platform=? AND source_row_id=? AND eval_stage='AI_DEEP' AND coalesce(stale_flag,0)=0
                            ORDER BY updated_at DESC LIMIT 1
                            """, normPlat, jobId);
                }
                if (!evalRows.isEmpty()) {
                    hasStage1Eval = true;
                    var er = evalRows.getFirst();
                    String prepJson = Objects.toString(er.get("interview_prep_json"), "");
                    String qJson = Objects.toString(er.get("interview_questions_json"), "");
                    LocalDateTime evalAnalyzedAt = parseLocalDateTimeQuietly(Objects.toString(er.get("analyzed_at"), null));
                    Long evalScoringRev = er.get("scoring_revision") instanceof Number n ? n.longValue() : null;
                    if (!prepJson.isBlank() || !qJson.isBlank()) {
                        Map<String, Object> existingPrep = new LinkedHashMap<>();
                        existingPrep.put("reusedExistingPrep", true);
                        existingPrep.put("updatedAt", Objects.toString(er.get("updated_at"), ""));
                        if (!prepJson.isBlank()) {
                            Phase3Models.InterviewPrepPackDto parsedPrep = AiDeepAnalysisService.parseInterviewPrep(prepJson);
                            if (parsedPrep != null) {
                                Map<String, Phase3Models.InterviewPrepPackDto> rounds = parsedPrep.getRoundPacks();
                                if (rounds != null && !rounds.isEmpty()) {
                                    savedRoundKeys.addAll(rounds.keySet());
                                    existingPrep.put("savedRounds", rounds.keySet().stream()
                                            .map(r -> r + "(" + Phase3Models.interviewRoundLabel(r) + ")")
                                            .toList());
                                }
                                Phase3Models.InterviewPrepPackDto chosen;
                                boolean exactRoundHit;
                                if (targetRoundType != null) {
                                    chosen = AiDeepAnalysisService.findRoundPack(parsedPrep, targetRoundType);
                                    exactRoundHit = chosen != null;
                                    // 未命中指定轮次时，仅允许回退到通用总览，绝不拿 HR 面等其他专属轮次冒充当前轮次
                                    if (chosen == null && !Phase3Models.INTERVIEW_ROUND_GENERAL.equals(targetRoundType)) {
                                        chosen = AiDeepAnalysisService.findRoundPack(parsedPrep, Phase3Models.INTERVIEW_ROUND_GENERAL);
                                    }
                                } else {
                                    chosen = AiDeepAnalysisService.findRoundPack(parsedPrep, Phase3Models.INTERVIEW_ROUND_GENERAL);
                                    if (chosen == null) chosen = parsedPrep;
                                    exactRoundHit = chosen != null
                                            && Phase3Models.INTERVIEW_ROUND_GENERAL.equals(
                                                    Phase3Models.normalizeInterviewRoundType(chosen.getRoundType()));
                                }
                                existingPrep.put("exactRoundHit", exactRoundHit);
                                hasExactRoundPrep = exactRoundHit;
                                if (chosen != null) {
                                    boolean roundStale = (evalAnalyzedAt != null && chosen.getSourceAnalyzedAt() != null
                                            && !Objects.equals(chosen.getSourceAnalyzedAt(), evalAnalyzedAt))
                                            || (evalScoringRev != null && chosen.getSourceScoringRevision() != null
                                            && !Objects.equals(chosen.getSourceScoringRevision(), evalScoringRev));
                                    String usedIntelHash = chosen.getSourceIntelInputHash();
                                    boolean intelChanged = jobIntelService != null && (usedIntelHash == null
                                            ? !currentIntelLogs.isEmpty()
                                            : !JobIntelService.matchesStoredIntelHash(usedIntelHash, currentIntelLogs));
                                    if (exactRoundHit) {
                                        prepStale = roundStale;
                                        intelUpdatedAfterPrep = intelChanged;
                                    }
                                    existingPrep.put("matchedRoundType", Phase3Models.normalizeInterviewRoundType(chosen.getRoundType()));
                                    existingPrep.put("matchedRoundLabel", Phase3Models.interviewRoundLabel(chosen.getRoundType()));
                                    existingPrep.put("stale", roundStale);
                                    existingPrep.put("intelUpdatedAfterPrep", intelChanged);
                                    if (roundStale || intelChanged) {
                                        existingPrep.put("staleNotice", intelChanged && !roundStale
                                                ? "你在生成该轮攻略后补充或修改了一手情报，请优先以最新 confirmedJobIntel 为准，并提示用户可点击下方卡片更新本轮攻略。"
                                                : "该轮攻略生成于旧版研判，请仅作历史参考，并优先以最新岗位要求、简历与一手情报为准。");
                                    }
                                    if (chosen.getMarkdownBrief() != null && !chosen.getMarkdownBrief().isBlank()) {
                                        existingPrep.put("stage2Prep", AgentEgressSanitizer.clip(chosen.getMarkdownBrief(), 2000));
                                    } else {
                                        Map<String, Object> compactPrep = new LinkedHashMap<>();
                                        if (chosen.getRoundStrategyTip() != null) compactPrep.put("roundStrategyTip", chosen.getRoundStrategyTip());
                                        if (chosen.getCustomFocusNote() != null) compactPrep.put("customFocusNote", chosen.getCustomFocusNote());
                                        if (chosen.getOpeningPitch() != null) compactPrep.put("openingPitch", chosen.getOpeningPitch());
                                        if (chosen.getPredictedQuestions() != null) compactPrep.put("predictedQuestions", chosen.getPredictedQuestions());
                                        if (chosen.getStarScripts() != null) compactPrep.put("starScripts", chosen.getStarScripts());
                                        if (chosen.getWeaknessDefenses() != null) compactPrep.put("weaknessDefenses", chosen.getWeaknessDefenses());
                                        if (chosen.getReverseQuestions() != null) compactPrep.put("reverseQuestions", chosen.getReverseQuestions());
                                        if (chosen.getSalaryNegotiationScript() != null) compactPrep.put("salaryNegotiationScript", chosen.getSalaryNegotiationScript());
                                        existingPrep.put("stage2Prep", AgentEgressSanitizer.clip(json.writeValueAsString(compactPrep), 2000));
                                    }
                                } else {
                                    existingPrep.put("reusedExistingPrep", false);
                                    existingPrep.put("notice", "本岗尚未生成「" + Phase3Models.interviewRoundLabel(targetRoundType)
                                            + "」或通用攻略，请直接基于最新 JD、真实简历、已确认补充经历与一手情报组织本轮准备，并提示用户可点击下方卡片一键生成并保存本轮完整攻略。");
                                }
                            } else {
                                existingPrep.put("stage2Prep", AgentEgressSanitizer.clip(prepJson, 2000));
                            }
                        }
                        if (!qJson.isBlank() && !existingPrep.containsKey("stage2Prep")) {
                            existingPrep.put("reverseQuestions", AgentEgressSanitizer.clip(qJson, 900));
                        }
                        out.put("existingInterviewPrep", existingPrep);
                    }
                }
            } catch (Exception ignored) {}
        }

        // 优先使用原始简历；若原稿已删仅剩用户已保存的优化母版，平滑兜底读取并附防夸大提示，不再拒读
        Long masterId = null;
        if (userResumeService != null) {
            var resolved = resolveSourceMasterDetail(explicitResumeId, trackId, true);
            if (resolved != null && resolved.resume() != null) {
                masterId = resolved.resume().getId();
                String rawText = extractSourceResumeText(resolved);
                out.put("resumeMarkdown", AgentEgressSanitizer.clip(
                        AgentEgressSanitizer.sanitizeResume(rawText, Objects.toString(resolved.resume().getTitle(), "")), 1600));
                if ("AI_OPTIMIZED".equalsIgnoreCase(resolved.resume().getGeneratedOrigin())) {
                    out.put("resumeSource", "AI_OPTIMIZED_MASTER");
                    out.put("resumeSourceNotice", "当前参考的是用户已确认保存的优化母版（原稿已删除），提问与答法建议请忠于现有事实，不要在其基础上继续夸大。");
                }
            }
        }
        if (careerContext != null) {
            var interviewCtx = careerContext.interview(trackId, masterId, targetJobHint);
            if (!interviewCtx.text().isBlank()) {
                out.put("confirmedExperiences", AgentEgressSanitizer.clip(interviewCtx.text(), 600));
            }
        }
        if (!currentIntelLogs.isEmpty()) {
            out.put("confirmedJobIntel", selectRecentIntelForAgent(currentIntelLogs, 5, 350, 1200));
        }
        Map<String, Object> reviewedDraft = buildReviewedTailoredDraft(ctxReq);
        if (reviewedDraft != null) {
            out.put("tailoredDraftBeingReviewed", reviewedDraft);
        }

        List<AgentCard> cards = new ArrayList<>();
        if (platform != null && !platform.isBlank() && jobId != null && jobId > 0) {
            String normPlatform = ScoringModels.normalizePlatform(platform);
            String effectiveRound = targetRoundType != null ? targetRoundType : Phase3Models.INTERVIEW_ROUND_GENERAL;
            Map<String, Object> prepCard = new LinkedHashMap<>();
            prepCard.put("platform", normPlatform);
            prepCard.put("jobId", jobId);
            if (trackId != null && trackId > 0) prepCard.put("trackId", trackId);
            prepCard.put("companyName", resolvedCompanyName);
            prepCard.put("jobTitle", resolvedJobTitle);
            prepCard.put("roundType", effectiveRound);
            prepCard.put("roundLabel", Phase3Models.interviewRoundLabel(effectiveRound));
            prepCard.put("hasStage1Eval", hasStage1Eval);
            prepCard.put("hasExactRoundPrep", hasExactRoundPrep);
            prepCard.put("prepStale", prepStale);
            prepCard.put("intelUpdatedAfterPrep", intelUpdatedAfterPrep);
            prepCard.put("savedRounds", savedRoundKeys);
            String routeSeg = ScoringModels.PLATFORM_JOB51.equals(normPlatform) ? "51job" : normPlatform;
            StringBuilder href = new StringBuilder("/")
                    .append(routeSeg)
                    .append("?tab=advisor&jobId=").append(jobId)
                    .append("&stage=stage2&round=").append(effectiveRound);
            if (trackId != null && trackId > 0) href.append("&trackId=").append(trackId);
            prepCard.put("stage2Href", href.toString());
            cards.add(new AgentCard("INTERVIEW_PREP_ACTION", prepCard));
        }

        String sanitized = AgentEgressSanitizer.wrapUntrustedData("面试准备聚合资料", json.writeValueAsString(out));
        return new ToolOutcome(true, sanitized, cards, null);
    }

    /** C3: 四阶段求职复盘工具——严格区分「找岗筛选（用户主动忽略）」与「投递/沟通/面试（企业推进）」，绝不混淆口径。 */
    private ToolOutcome runFunnelReview(JSONObject args, ChatRequest ctxReq) throws Exception {
        Long trackId = preferUserLong(ctxReq != null ? ctxReq.trackId() : null, args, "trackId");
        int days = Math.max(7, Math.min(180, args.optInt("days", 30)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("windowDays", days);

        // 阶段 1：找岗筛选（用户主动忽略 / 拉黑原因，明确标明“非企业拒绝”）
        Map<String, Object> stage1 = new LinkedHashMap<>();
        stage1.put("dataScopeNote", "以下数据仅反映用户主动忽略或拉黑岗位的原因（说明找岗条件与范围），不代表企业拒绝。");
        if (jobFeedbackService != null) {
            try {
                JobFeedbackService.FeedbackInsightsDto ins = jobFeedbackService.getInsights(days, trackId);
                if (ins != null) {
                    stage1.put("userIgnoreCount", ins.getIgnoreCount());
                    stage1.put("userBlacklistCount", ins.getBlacklistCount());
                    stage1.put("topUserScreeningReasons", ins.getReasonDistribution() != null
                            ? ins.getReasonDistribution().stream().limit(5).map(r -> Map.of(
                                    "label", Objects.toString(r.getLabel(), ""),
                                    "count", r.getCount())).toList()
                            : List.of());
                }
            } catch (Exception ignored) {}
        }
        out.put("stage1_discoveryAndUserScreening", stage1);

        // 阶段 2 & 3：投递、沟通与面试漏斗统计（严格对齐 days 时间窗与可选 trackId 方向过滤）
        String cutoff = java.time.LocalDateTime.now().minusDays(days).toString().substring(0, 19);
        Map<String, Integer> stageCounts = new LinkedHashMap<>();
        int delivered = 0, replied = 0, interviewed = 0, offers = 0, rejected = 0;
        List<Map<String, Object>> recentRejections = new ArrayList<>();
        if (agentStore != null) {
            try {
                boolean hasTrackFilter = trackId != null && trackId > 0;
                List<Map<String, Object>> rows = hasTrackFilter
                        ? agentStore.db.queryForList("""
                                SELECT stage, count(*) AS cnt FROM job_application_tracker
                                WHERE removed_at IS NULL
                                  AND coalesce(stage_updated_at, updated_at, created_at) >= ?
                                  AND track_id = ?
                                GROUP BY stage
                                """, cutoff, trackId)
                        : agentStore.db.queryForList("""
                                SELECT stage, count(*) AS cnt FROM job_application_tracker
                                WHERE removed_at IS NULL
                                  AND coalesce(stage_updated_at, updated_at, created_at) >= ?
                                GROUP BY stage
                                """, cutoff);
                for (var r : rows) {
                    String st = Objects.toString(r.get("stage"), "");
                    int cnt = r.get("cnt") instanceof Number n ? n.intValue() : 0;
                    stageCounts.put(st, cnt);
                    if (Set.of("DELIVERED", "APPLIED", "VIEWED", "REPLIED", "INTERVIEW_SCHEDULED", "INTERVIEWING", "OFFER", "REJECTED").contains(st)) {
                        delivered += cnt;
                    }
                    if (Set.of("REPLIED", "INTERVIEW_SCHEDULED", "INTERVIEWING", "OFFER").contains(st)) replied += cnt;
                    if (Set.of("INTERVIEW_SCHEDULED", "INTERVIEWING", "OFFER").contains(st)) interviewed += cnt;
                    if ("OFFER".equals(st)) offers += cnt;
                    if ("REJECTED".equals(st)) rejected += cnt;
                }
                List<Map<String, Object>> rejRows = hasTrackFilter
                        ? agentStore.db.queryForList("""
                                SELECT company_name, job_name, user_notes, rejection_review_json, updated_at FROM job_application_tracker
                                WHERE removed_at IS NULL AND stage='REJECTED'
                                  AND coalesce(stage_updated_at, updated_at, created_at) >= ?
                                  AND track_id = ?
                                ORDER BY coalesce(stage_updated_at, updated_at, created_at) DESC LIMIT 5
                                """, cutoff, trackId)
                        : agentStore.db.queryForList("""
                                SELECT company_name, job_name, user_notes, rejection_review_json, updated_at FROM job_application_tracker
                                WHERE removed_at IS NULL AND stage='REJECTED'
                                  AND coalesce(stage_updated_at, updated_at, created_at) >= ?
                                ORDER BY coalesce(stage_updated_at, updated_at, created_at) DESC LIMIT 5
                                """, cutoff);
                for (var r : rejRows) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("company", Objects.toString(r.get("company_name"), ""));
                    item.put("jobName", Objects.toString(r.get("job_name"), ""));
                    String noteVal = Objects.toString(r.get("user_notes"), "");
                    if (noteVal.isBlank() && r.get("rejection_review_json") != null) {
                        noteVal = Objects.toString(r.get("rejection_review_json"), "");
                    }
                    item.put("notes", AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(noteVal), 160));
                    item.put("updatedAt", Objects.toString(r.get("updated_at"), ""));
                    recentRejections.add(item);
                }
            } catch (Exception ignored) {}
        }
        out.put("stage2_deliveryAndCommunication", Map.of(
                "windowDays", days,
                "trackFiltered", trackId != null && trackId > 0,
                "totalTrackedApplied", delivered,
                "repliedCount", replied,
                "rejectedCount", rejected,
                "stageBreakdown", stageCounts
        ));

        // 阶段 4：面试表现与简历版本观察（严守匿名化，绝不外发含真实姓名的简历标题；按时间窗与可选方向过滤）
        List<Map<String, Object>> resumeObservations = new ArrayList<>();
        if (agentStore != null) {
            try {
                boolean hasTrackFilter = trackId != null && trackId > 0;
                List<Map<String, Object>> convRows = hasTrackFilter
                        ? agentStore.db.queryForList("""
                                WITH per_job AS (
                                  SELECT resume_revision_tag tag, platform, job_id, max(id) last_id,
                                    max(event_type='DELIVERY') sent, max(stage='REPLIED') replied,
                                    max(stage IN ('INTERVIEW_SCHEDULED','INTERVIEWING')) interviewed, max(stage='OFFER') offered
                                  FROM agent_event_log
                                  WHERE resume_revision_tag IS NOT NULL AND occurred_at >= ? AND track_id = ?
                                  GROUP BY resume_revision_tag, platform, job_id
                                )
                                SELECT tag, r.id AS rid, r.resume_kind, count(*) contacted, sum(replied) replied, sum(interviewed) interviewed, sum(offered) offered
                                FROM per_job LEFT JOIN user_resume r ON r.id=CAST(substr(tag,1,instr(tag,'@')-1) AS INTEGER)
                                WHERE sent=1 GROUP BY tag, r.id, r.resume_kind ORDER BY max(last_id) DESC LIMIT 6
                                """, cutoff, trackId)
                        : agentStore.db.queryForList("""
                                WITH per_job AS (
                                  SELECT resume_revision_tag tag, platform, job_id, max(id) last_id,
                                    max(event_type='DELIVERY') sent, max(stage='REPLIED') replied,
                                    max(stage IN ('INTERVIEW_SCHEDULED','INTERVIEWING')) interviewed, max(stage='OFFER') offered
                                  FROM agent_event_log
                                  WHERE resume_revision_tag IS NOT NULL AND occurred_at >= ?
                                  GROUP BY resume_revision_tag, platform, job_id
                                )
                                SELECT tag, r.id AS rid, r.resume_kind, count(*) contacted, sum(replied) replied, sum(interviewed) interviewed, sum(offered) offered
                                FROM per_job LEFT JOIN user_resume r ON r.id=CAST(substr(tag,1,instr(tag,'@')-1) AS INTEGER)
                                WHERE sent=1 GROUP BY tag, r.id, r.resume_kind ORDER BY max(last_id) DESC LIMIT 6
                                """, cutoff);
                for (var r : convRows) {
                    Map<String, Object> obs = new LinkedHashMap<>();
                    String anonLabel = r.get("rid") instanceof Number n
                            ? ("TAILORED".equalsIgnoreCase(Objects.toString(r.get("resume_kind"), ""))
                                    ? "定制简历 #" + n.longValue()
                                    : "我的简历 #" + n.longValue())
                            : "已投简历";
                    obs.put("resumeLabel", anonLabel);
                    obs.put("contacted", r.get("contacted"));
                    obs.put("replied", r.get("replied"));
                    obs.put("interviewed", r.get("interviewed"));
                    obs.put("offered", r.get("offered"));
                    resumeObservations.add(obs);
                }
            } catch (Exception ignored) {}
        }
        out.put("stage3_4_interviewAndResumeObservations", Map.of(
                "interviewedCount", interviewed,
                "offerCount", offers,
                "recentRejectedRecords", recentRejections,
                "resumeVersionObservations", resumeObservations,
                "caution", "简历版本转化仅反映样本观察，不可直接断言单一因果；请按找岗→投递→沟通→面试四段给出 1~3 条最务实的调整建议。"
        ));

        Map<String, Object> cardPayload = new LinkedHashMap<>();
        cardPayload.put("delivered", delivered);
        cardPayload.put("replied", replied);
        cardPayload.put("interviewed", interviewed);
        cardPayload.put("offers", offers);
        cardPayload.put("rejected", rejected);
        cardPayload.put("windowDays", days);
        cardPayload.put("offersHref", "/offers");

        String sanitized = AgentEgressSanitizer.wrapUntrustedData("四阶段求职复盘数据", json.writeValueAsString(out));
        return new ToolOutcome(true, sanitized, List.of(new AgentCard("FUNNEL_BRIEF", cardPayload)), null);
    }

    private ToolOutcome runGetResumeAndFacts(JSONObject args, ChatRequest ctxReq) throws Exception {
        // 用户通过界面显式关联的简历与方向拥有最高优先级，绝不允许模型参数擅自篡改或跨份串读
        Long trackId = preferUserLong(ctxReq != null ? ctxReq.trackId() : null, args, "trackId");
        Long explicitResumeId = preferUserLong(ctxReq != null ? ctxReq.resumeId() : null, args, "resumeId");
        String hint = optStr(args, "targetJobHint", ctxReq != null ? ctxReq.message() : "");
        Map<String, Object> out = new LinkedHashMap<>();
        Long masterId = null;

        Map<String, Object> reviewedDraft = buildReviewedTailoredDraft(ctxReq);
        int resumeBudget = reviewedDraft != null ? 2800 : 3800;
        int profileBudget = reviewedDraft != null ? 1100 : 1400;

        // 优先回溯原始母版；若用户已删除原稿、仅保留自己确认过的 AI_OPTIMIZED 母版，则平滑兜底读取并附防夸大提示，不再一刀切拒读
        if (userResumeService != null) {
            UserResumeService.ResumeDetailResult resolved = resolveSourceMasterDetail(explicitResumeId, trackId, true);
            if (resolved != null && resolved.resume() != null) {
                masterId = resolved.resume().getId();
                boolean isAiOptMaster = "AI_OPTIMIZED".equalsIgnoreCase(resolved.resume().getGeneratedOrigin());
                out.put("resumeId", masterId);
                // 统一使用匿名标识，绝不把含真实姓名的简历档案标题直传大模型
                out.put("resumeTitle", isAiOptMaster ? "已保存的优化简历 #" + masterId : "原始简历 #" + masterId);
                if (isAiOptMaster) {
                    out.put("resumeSource", "AI_OPTIMIZED_MASTER");
                    out.put("resumeSourceNotice", "当前使用你已保存的优化母版作为参考（原始导入稿已删除），请严格忠于现有正文，不要在其基础上继续夸大或编造数据。");
                }
                String rawResumeText = extractSourceResumeText(resolved);
                out.put("resumeMarkdown", AgentEgressSanitizer.clip(
                        AgentEgressSanitizer.sanitizeResume(rawResumeText, Objects.toString(resolved.resume().getTitle(), "")), resumeBudget));
            } else {
                out.put("resumeNotice", explicitResumeId != null
                        ? "未找到该简历对应的可用母版，请先在「简历中心」上传或选择一份简历。"
                        : "尚未上传本地简历，请先在「简历中心」上传一份简历。");
            }
        } else if (toolFacade != null) {
            try {
                Map<String, Object> r = toolFacade.getResume(trackId);
                boolean isAiOpt = "AI_OPTIMIZED".equalsIgnoreCase(Objects.toString(r.get("generatedOrigin"), ""));
                Object rid = r.get("resumeId");
                if (rid instanceof Number n) masterId = n.longValue();
                out.put("resumeId", rid);
                out.put("resumeTitle", masterId != null
                        ? (isAiOpt ? "已保存的优化简历 #" + masterId : "原始简历 #" + masterId)
                        : (isAiOpt ? "已保存的优化简历" : "原始简历"));
                if (isAiOpt) {
                    out.put("resumeSource", "AI_OPTIMIZED_MASTER");
                    out.put("resumeSourceNotice", "当前使用你已保存的优化母版作为参考（原始导入稿已删除），请严格忠于现有正文，不要在其基础上继续夸大或编造数据。");
                }
                String rawResumeText = Objects.toString(r.get("sanitizedText"), "");
                if (rawResumeText.isBlank()) rawResumeText = Objects.toString(r.get("summaryText"), "");
                out.put("resumeMarkdown", AgentEgressSanitizer.clip(
                        AgentEgressSanitizer.sanitizeResume(rawResumeText, Objects.toString(r.get("title"), "")), resumeBudget));
            } catch (Exception e) {
                out.put("resumeNotice", "尚未上传本地简历母版");
            }
        } else {
            out.put("resumeNotice", "尚未上传本地简历母版");
        }
        if (reviewedDraft != null) {
            out.put("tailoredDraftBeingReviewed", reviewedDraft);
        }
        if (careerContext != null) {
            var core = careerContext.core(trackId, masterId, hint);
            if (!core.text().isBlank()) out.put("careerProfile", AgentEgressSanitizer.clip(core.text(), profileBudget));
        }
        if (factSelector != null) {
            List<String> facts = factSelector.forJob(trackId, masterId, hint, 6);
            if (!facts.isEmpty()) out.put("confirmedFacts", facts);
        }
        String sanitized = AgentEgressSanitizer.sanitizeToolJson(json.writeValueAsString(out), 8000);
        return new ToolOutcome(true, sanitized, List.of(), null);
    }

    /**
     * 当用户在「岗位定制稿」查看候选稿或定稿并点击「问参谋」时，明确区分并读取当前页面正在审阅的定制稿正文，
     * 同时保持 resumeMarkdown 仍为原始简历，既让参谋真正读到定制稿内容，又严守反自我强化边界。
     */
    private Map<String, Object> buildReviewedTailoredDraft(ChatRequest ctxReq) {
        if (ctxReq == null || ctxReq.workspaceId() == null || ctxReq.workspaceId() <= 0 || userResumeService == null) {
            return null;
        }
        try {
            UserResumeService.ResumeDetailResult ws = userResumeService.getResumeDetail(ctxReq.workspaceId());
            if (ws == null || ws.resume() == null || !"TAILORED".equalsIgnoreCase(ws.resume().getResumeKind())) {
                return null;
            }
            var pending = ws.resume().getPendingCandidate();
            String stageReq = Objects.toString(ctxReq.draftStage(), "").trim().toUpperCase(Locale.ROOT);
            boolean useCandidate = ("CANDIDATE".equals(stageReq) || (stageReq.isEmpty() && pending != null))
                    && pending != null
                    && pending.getTailoredMarkdown() != null
                    && !pending.getTailoredMarkdown().isBlank();
            String rawMd = useCandidate ? pending.getTailoredMarkdown() : extractSourceResumeText(ws);
            if (rawMd == null || rawMd.isBlank()) return null;
            String greeting = useCandidate
                    ? Objects.toString(pending.getTailoredGreeting(), "")
                    : Objects.toString(ws.summaryText(), "");
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("workspaceId", ws.resume().getId());
            block.put("draftStage", useCandidate ? "CANDIDATE" : "ACCEPTED");
            block.put("draftStageLabel", useCandidate ? "待采纳候选稿" : "当前投递定稿");
            block.put("targetCompany", Objects.toString(ws.resume().getTargetCompanyName(), ""));
            block.put("targetJobTitle", Objects.toString(ws.resume().getTargetJobTitle(), ""));
            block.put("markdown", AgentEgressSanitizer.clip(
                    AgentEgressSanitizer.sanitizeResume(rawMd, Objects.toString(ws.resume().getTitle(), "")), 2400));
            if (!greeting.isBlank()) {
                block.put("tailoredGreeting", AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(greeting), 300));
            }
            block.put("boundaryNote", "以上为当前界面正在审阅的岗位定制稿件，仅供点评精炼或面试预测；求职者真实经历仍以原始简历 resumeMarkdown 为唯一事实基准。");
            return block;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String extractSourceResumeText(UserResumeService.ResumeDetailResult resolved) {
        if (resolved == null || resolved.resume() == null) return "";
        if (resolved.resume().isManuallyEditedText()) {
            String md = resolved.draft() != null ? Objects.toString(resolved.draft().getStructuredMarkdown(), "") : "";
            return !md.isBlank() ? md : Objects.toString(resolved.sanitizedText(), "");
        }
        String md = resolved.draft() != null ? Objects.toString(resolved.draft().getStructuredMarkdown(), "") : "";
        if (!md.isBlank()) return md;
        String san = Objects.toString(resolved.sanitizedText(), "");
        if (!san.isBlank()) return san;
        return Objects.toString(resolved.summaryText(), "");
    }

    /**
     * 统一母版溯源：显式 resumeId → 方向绑定母版 → 全局活跃原始母版。
     * 优先通过 evidenceForScoring 回溯原始底稿防自我强化；若原始稿已删、仅剩用户确认保存的 AI_OPTIMIZED 母版，
     * 在只读参考场景（allowAiOptimizedFallback=true）下允许兜底读取，避免用户无简历可用。
     */
    private UserResumeService.ResumeDetailResult resolveSourceMasterDetail(
            Long explicitResumeId, Long trackId, boolean allowAiOptimizedFallback
    ) {
        if (userResumeService == null) return null;
        if (explicitResumeId != null && explicitResumeId > 0) {
            return resolveToOriginalMaster(explicitResumeId, allowAiOptimizedFallback);
        }
        if (trackId != null && trackId > 0 && jobTrackService != null) {
            try {
                JobTrackEntity track = jobTrackService.getTrackEntityById(trackId);
                if (track != null && track.getResumeId() != null && track.getResumeId() > 0) {
                    UserResumeService.ResumeDetailResult d = resolveToOriginalMaster(track.getResumeId(), allowAiOptimizedFallback);
                    if (d != null) return d;
                }
            } catch (Exception ignored) {}
        }
        try {
            List<ResumeModels.ResumeSummaryDto> all = userResumeService.listResumes();
            ResumeModels.ResumeSummaryDto fallbackOriginal = null;
            ResumeModels.ResumeSummaryDto fallbackAiMaster = null;
            for (ResumeModels.ResumeSummaryDto item : all) {
                if (item == null || "TAILORED".equalsIgnoreCase(item.getResumeKind())) continue;
                if ("AI_OPTIMIZED".equalsIgnoreCase(item.getGeneratedOrigin())) {
                    if (allowAiOptimizedFallback && (item.isActive() || fallbackAiMaster == null)) {
                        fallbackAiMaster = item;
                    }
                    continue;
                }
                if (item.isActive()) {
                    return userResumeService.getResumeDetail(item.getId());
                }
                if (fallbackOriginal == null) fallbackOriginal = item;
            }
            if (fallbackOriginal != null) {
                return userResumeService.getResumeDetail(fallbackOriginal.getId());
            }
            Long globalId = userResumeService.resolveGlobalDefaultMasterResumeId(true);
            if (globalId != null) {
                UserResumeService.ResumeDetailResult d = resolveToOriginalMaster(globalId, allowAiOptimizedFallback);
                if (d != null) return d;
            }
            if (allowAiOptimizedFallback && fallbackAiMaster != null) {
                return userResumeService.getResumeDetail(fallbackAiMaster.getId());
            }
        } catch (Exception ignored) {}
        return null;
    }

    private UserResumeService.ResumeDetailResult resolveToOriginalMaster(Long resumeId, boolean allowAiOptimizedFallback) {
        if (resumeId == null || resumeId <= 0 || userResumeService == null) return null;
        UserResumeService.ResumeDetailResult detail = userResumeService.getResumeDetail(resumeId);
        if (detail == null || detail.resume() == null) return null;
        String kind = detail.resume().getResumeKind();
        String origin = detail.resume().getGeneratedOrigin();
        if ("TAILORED".equalsIgnoreCase(kind) || "AI_OPTIMIZED".equalsIgnoreCase(origin)) {
            try {
                return userResumeService.evidenceForScoring(resumeId);
            } catch (Exception ignored) {
                // 原稿已删除时，若用户只剩自己确认保存的 AI_OPTIMIZED 母版，只读场景平滑兜底，不直接报错拒读
                if (allowAiOptimizedFallback && !"TAILORED".equalsIgnoreCase(kind) && "AI_OPTIMIZED".equalsIgnoreCase(origin)) {
                    return detail;
                }
                return null;
            }
        }
        return detail;
    }

    private static List<Map<String, Object>> selectRecentIntelForAgent(
            List<M3DecisionModels.JobIntelLogDto> logs, int maxItems, int perItemChars, int totalBudgetChars
    ) {
        if (logs == null || logs.isEmpty()) return List.of();
        Comparator<M3DecisionModels.JobIntelLogDto> newestFirst = Comparator
                .comparing(M3DecisionModels.JobIntelLogDto::getUpdatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(M3DecisionModels.JobIntelLogDto::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(M3DecisionModels.JobIntelLogDto::getId, Comparator.nullsFirst(Comparator.naturalOrder()))
                .reversed();
        List<M3DecisionModels.JobIntelLogDto> recentDesc = logs.stream().sorted(newestFirst).toList();
        List<Map<String, Object>> selected = new ArrayList<>();
        int budgetUsed = 0;
        for (var l : recentDesc) {
            if (selected.size() >= maxItems) break;
            String content = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(l.getContent()), perItemChars);
            String title = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(l.getTitle()), 80);
            int entryLen = content.length() + title.length() + 40;
            if (!selected.isEmpty() && budgetUsed + entryLen > totalBudgetChars) break;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sourceType", Objects.toString(l.getSourceType(), ""));
            item.put("sourceLabel", M3DecisionModels.sourceTypeLabel(l.getSourceType()));
            item.put("title", title);
            item.put("content", content);
            if (l.getCreatedAt() != null) item.put("createdAt", l.getCreatedAt());
            selected.add(item);
            budgetUsed += entryLen;
        }
        Collections.reverse(selected);
        return selected;
    }

    private ToolOutcome runListTracksAndStatus() throws Exception {
        if (toolFacade == null) return new ToolOutcome(false, "{\"error\":\"状态服务未就绪\"}", List.of(), "状态服务未就绪");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tracks", toolFacade.listTracks(false));
        out.put("dailyStatus", toolFacade.getDailyStatus(3, 8, INTERNAL_READ_CTX));
        return new ToolOutcome(true, AgentEgressSanitizer.sanitizeToolJson(json.writeValueAsString(out), 8000), List.of(), null);
    }

    private ToolOutcome runMarketInsights(JSONObject args) throws Exception {
        if (toolFacade == null) return new ToolOutcome(false, "{\"error\":\"行情服务未就绪\"}", List.of(), "行情服务未就绪");
        Map<String, Object> res = toolFacade.marketInsights(
                optStr(args, "city", null), optStr(args, "keyword", null), null);
        return new ToolOutcome(true, AgentEgressSanitizer.sanitizeToolJson(json.writeValueAsString(res), 8000), List.of(), null);
    }

    private ToolOutcome runTailorResume(JSONObject args, ChatRequest ctxReq) throws Exception {
        if (resumeTailorService == null || userResumeService == null) {
            return new ToolOutcome(false, "{\"error\":\"简历定制服务未就绪\"}", List.of(), "简历定制服务未就绪");
        }
        // B1: 服务端二次授权门禁——非明确定制意图/追问续写，绝不允许模型越权写入或覆盖简历草稿
        if (!isTailorIntentAuthorized(ctxReq)) {
            return new ToolOutcome(false,
                    "{\"blocked\":true,\"error\":\"用户本轮未要求生成或修改简历，已拦截写入操作；如需定制请先征得用户确认。\"}",
                    List.of(), "未授权写入简历");
        }

        // 用户显式选中的岗位、方向、简历和草稿拥有最高优先级，绝不允许模型参数越权覆盖
        Long pinnedJobId = ctxReq != null && ctxReq.jobId() != null && ctxReq.jobId() > 0 ? ctxReq.jobId() : null;
        String platform = pinnedJobId != null
                ? preferUserStr(ctxReq.platform(), args, "platform")
                : optStr(args, "platform", ctxReq != null ? ctxReq.platform() : null);
        Long jobId = preferUserLong(pinnedJobId, args, "jobId");
        Long trackId = preferUserLong(ctxReq != null ? ctxReq.trackId() : null, args, "trackId");
        Long explicitResumeId = preferUserLong(ctxReq != null ? ctxReq.resumeId() : null, args, "resumeId");
        Long workspaceId = preferUserLong(ctxReq != null ? ctxReq.workspaceId() : null, args, "workspaceId");
        String questionId = preferUserStr(ctxReq != null ? ctxReq.questionId() : null, args, "questionId");
        String expectedAtRaw = ctxReq != null ? ctxReq.expectedUpdatedAt() : null;
        String focus = optStr(args, "userFocusNote", null);
        boolean answering = questionId != null && !questionId.isBlank();

        // B8: 追问续写模式——直接定位同一份定制草稿并传递 workspaceId + expectedUpdatedAt + questionId + answer
        Long sourceMasterId = null;
        LocalDateTime expectedUpdatedAt = parseLocalDateTimeQuietly(expectedAtRaw);
        String mode = jobId != null && jobId > 0 ? "JOB" : "GENERAL";
        String normalizedPlatform = platform != null ? ScoringModels.normalizePlatform(platform) : null;

        if (answering) {
            if (workspaceId == null || workspaceId <= 0) {
                return new ToolOutcome(false, "{\"error\":\"缺少正在更新的定制草稿标识，请重新点开追问再回答\"}", List.of(), "缺少草稿 ID");
            }
            UserResumeService.ResumeDetailResult wsDetail = userResumeService.getResumeDetail(workspaceId);
            if (wsDetail == null || wsDetail.resume() == null) {
                return new ToolOutcome(false, "{\"error\":\"未找到对应的定制简历草稿\"}", List.of(), "草稿不存在");
            }
            var ws = wsDetail.resume();
            if (ws.getTailorMode() != null && !ws.getTailorMode().isBlank()) mode = ws.getTailorMode();
            if (ws.getTargetPlatform() != null && !ws.getTargetPlatform().isBlank()) normalizedPlatform = ws.getTargetPlatform();
            if (ws.getTargetJobId() != null) jobId = ws.getTargetJobId();
            if (ws.getTargetTrackId() != null) trackId = ws.getTargetTrackId();
            if (expectedUpdatedAt == null) expectedUpdatedAt = ws.getUpdatedAt();
            Long parentId = ws.getPendingCandidate() != null && ws.getPendingCandidate().getSourceResumeId() != null
                    ? ws.getPendingCandidate().getSourceResumeId()
                    : ws.getParentResumeId();
            var masterDetail = resolveSourceMasterDetail(parentId != null ? parentId : explicitResumeId, trackId, false);
            sourceMasterId = masterDetail != null && masterDetail.resume() != null ? masterDetail.resume().getId() : parentId;
        } else {
            var masterDetail = resolveSourceMasterDetail(explicitResumeId, trackId, false);
            sourceMasterId = masterDetail != null && masterDetail.resume() != null ? masterDetail.resume().getId() : null;
        }
        if (sourceMasterId == null) {
            return new ToolOutcome(false, "{\"error\":\"请先在「简历中心」上传一份原始简历\"}", List.of(), "未找到原始简历");
        }

        // 若同目标已存在定制工作区（含未采纳候选稿），沿用同一工作区并携带当前版本按新指令重生成草稿（绝不触碰已采纳投递定稿或原始母版）
        if (!answering) {
            UserResumeEntity existing = userResumeService.findOptimization(
                    sourceMasterId, mode, normalizedPlatform, jobId, trackId, workspaceId);
            if (existing == null && jobId != null && jobId > 0) {
                Long defaultTrackId = null;
                if (jobTrackService != null) {
                    try {
                        JobTrackEntity def = jobTrackService.getDefaultTrackEntity();
                        if (def != null) defaultTrackId = def.getId();
                    } catch (Exception ignored) {}
                }
                if (trackId == null && defaultTrackId != null) {
                    existing = userResumeService.findTailorWorkspaceForJob(normalizedPlatform, jobId, defaultTrackId);
                } else if (trackId != null && Objects.equals(trackId, defaultTrackId)) {
                    existing = userResumeService.findTailorWorkspaceForJob(normalizedPlatform, jobId, null);
                }
            }
            if (existing != null) {
                if (workspaceId == null) workspaceId = existing.getId();
                if (expectedUpdatedAt == null) expectedUpdatedAt = existing.getUpdatedAt();
            }
            if ((focus == null || focus.isBlank()) && ctxReq != null && ctxReq.message() != null && !ctxReq.message().isBlank()) {
                focus = AgentEgressSanitizer.clip(AgentEgressSanitizer.sanitizeField(ctxReq.message()), 300);
            }
        }

        String answerText = null;
        if (answering) {
            String rawAns = optStr(args, "answer", ctxReq != null ? ctxReq.message() : "");
            answerText = AgentEgressSanitizer.clip(stripFollowUpPrefix(rawAns), 380);
            if (answerText.isBlank()) {
                return new ToolOutcome(false, "{\"error\":\"请补充具体的真实经历内容后再更新简历草稿\"}", List.of(), "回答为空");
            }
        }

        ResumeModels.TailorResumeRequest req = ResumeModels.TailorResumeRequest.builder()
                .mode(mode)
                .workspaceId(workspaceId)
                .expectedUpdatedAt(expectedUpdatedAt)
                .questionId(answering ? questionId : null)
                .answer(answering ? answerText : null)
                .platform(normalizedPlatform)
                .jobId(jobId)
                .trackId(trackId)
                .userFocusNote(focus)
                .build();
        ResumeModels.ResumeTailorWorkbenchDto dto = resumeTailorService.tailorResume(sourceMasterId, req);

        String savedUpdatedAt = null;
        if (dto.getSavedResumeId() != null) {
            try {
                var savedDet = userResumeService.getResumeDetail(dto.getSavedResumeId());
                if (savedDet != null && savedDet.resume() != null && savedDet.resume().getUpdatedAt() != null) {
                    savedUpdatedAt = savedDet.resume().getUpdatedAt().toString();
                }
            } catch (Exception ignored) {}
        }

        AgentCard card = buildTailorCandidateCard(dto, savedUpdatedAt, false);
        Map<String, Object> llmSummary = new LinkedHashMap<>();
        llmSummary.put("status", answering ? "CANDIDATE_UPDATED_WITH_ANSWER" : "CANDIDATE_READY");
        llmSummary.put("savedResumeId", dto.getSavedResumeId());
        llmSummary.put("targetJob", Objects.toString(dto.getTargetCompanyName(), "") + " · " + Objects.toString(dto.getTargetJobTitle(), ""));
        llmSummary.put("changeSummary", dto.getChangeSummary());
        llmSummary.put("followUpQuestions", dto.getFollowUpQuestions());
        llmSummary.put("warnings", dto.getWarnings());
        return new ToolOutcome(true, AgentEgressSanitizer.sanitizeToolJson(json.writeValueAsString(llmSummary), 3500), List.of(card), null);
    }

    private static AgentCard buildTailorCandidateCard(
            ResumeModels.ResumeTailorWorkbenchDto dto, String savedUpdatedAt, boolean preservedExisting
    ) {
        Map<String, Object> cardPayload = new LinkedHashMap<>();
        cardPayload.put("savedResumeId", dto.getSavedResumeId());
        cardPayload.put("savedResumeUpdatedAt", savedUpdatedAt);
        cardPayload.put("sourceResumeId", dto.getSourceResumeId());
        cardPayload.put("targetPlatform", dto.getTargetPlatform());
        cardPayload.put("targetJobId", dto.getTargetJobId());
        cardPayload.put("targetTrackId", dto.getTargetTrackId());
        cardPayload.put("targetJobTitle", dto.getTargetJobTitle());
        cardPayload.put("targetCompanyName", dto.getTargetCompanyName());
        cardPayload.put("generationMode", dto.getGenerationMode());
        cardPayload.put("preservedExisting", preservedExisting);
        cardPayload.put("changeSummary", dto.getChangeSummary());
        cardPayload.put("tailoredSummary", dto.getTailoredSummary());
        cardPayload.put("tailoredGreeting", dto.getTailoredGreeting());
        cardPayload.put("changes", dto.getChanges() != null ? dto.getChanges().stream().limit(6).toList() : List.of());
        cardPayload.put("followUpQuestions", dto.getFollowUpQuestions() != null ? dto.getFollowUpQuestions() : List.of());
        cardPayload.put("warnings", dto.getWarnings() != null ? dto.getWarnings() : List.of());
        cardPayload.put("tailoredMarkdownPreview", AgentEgressSanitizer.clip(dto.getTailoredMarkdown(), 1600));
        return new AgentCard("TAILOR_CANDIDATE", cardPayload);
    }

    private static String stripFollowUpPrefix(String raw) {
        if (raw == null) return "";
        String trimmed = raw.strip();
        int idx = trimmed.indexOf("我的实际情况是：");
        if (idx >= 0 && idx < 80) {
            String rest = trimmed.substring(idx + "我的实际情况是：".length()).strip();
            if (!rest.isEmpty()) return rest;
        }
        return trimmed;
    }

    private static LocalDateTime parseLocalDateTimeQuietly(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return LocalDateTime.parse(raw.trim()); }
        catch (Exception ignored) { return null; }
    }

    private ToolOutcome runProposeMemory(String sessionId, JSONObject args, ChatRequest ctxReq) throws Exception {
        if (proposalService == null) {
            return new ToolOutcome(false, "{\"error\":\"记忆提案服务未就绪\"}", List.of(), "提案服务未就绪");
        }
        boolean isFact = args.optBoolean("isCareerFact", true);
        String title = optStr(args, "title", isFact ? "补充经历" : "求职偏好");
        String content = optStr(args, "content", "");
        String anchor = optStr(args, "experienceAnchor", "");
        String scope = optStr(args, "reuseScope", "ALL_RELATED");
        Long trackId = optLong(args, "trackId", ctxReq != null ? ctxReq.trackId() : null);

        ProposalDto prop = proposalService.proposeMemory(sessionId, isFact, title, content, anchor, scope, trackId, null);
        Map<String, Object> cardPayload = new LinkedHashMap<>();
        cardPayload.put("proposalId", prop.id());
        cardPayload.put("proposalType", prop.proposalType());
        cardPayload.put("title", prop.title());
        cardPayload.put("content", prop.summary());
        cardPayload.put("status", prop.status());
        cardPayload.put("payload", prop.payload());
        return new ToolOutcome(
                true,
                new JSONObject().put("proposalId", prop.id()).put("status", "PENDING_USER_CONFIRMATION").toString(),
                List.of(new AgentCard("MEMORY_PROPOSAL", cardPayload)),
                null
        );
    }

    private ToolOutcome runProposeJobIntel(String sessionId, JSONObject args, ChatRequest ctxReq) {
        if (proposalService == null) {
            return new ToolOutcome(false, "{\"error\":\"岗位情报提案服务未就绪\"}", List.of(), "提案服务未就绪");
        }
        Long pinnedJobId = ctxReq != null && ctxReq.jobId() != null && ctxReq.jobId() > 0 ? ctxReq.jobId() : null;
        String platform = pinnedJobId != null
                ? preferUserStr(ctxReq.platform(), args, "platform")
                : optStr(args, "platform", ctxReq != null ? ctxReq.platform() : null);
        Long jobId = preferUserLong(pinnedJobId, args, "jobId");
        Long trackId = preferUserLong(ctxReq != null ? ctxReq.trackId() : null, args, "trackId");
        if (jobId == null || jobId <= 0) {
            return new ToolOutcome(false, "{\"error\":\"请先关联具体岗位后再提议记入岗位情报\"}", List.of(), "缺少关联岗位");
        }
        String normPlatform = ScoringModels.normalizePlatform(platform);
        String companyName = "";
        String jobTitle = "";
        String conflictHint = null;
        if (toolFacade != null) {
            try {
                Map<String, Object> det = toolFacade.getJobDetail(null, normPlatform, jobId, null, trackId, INTERNAL_READ_CTX);
                if (det.get("job") instanceof Map<?, ?> j) {
                    companyName = Objects.toString(j.get("company"), "");
                    jobTitle = Objects.toString(j.get("title"), "");
                }
            } catch (Exception ignored) {}
        }
        if (agentStore != null) {
            try {
                Integer existingCnt = agentStore.db.queryForObject(
                        "SELECT count(*) FROM job_intel_log WHERE platform=? AND source_row_id=?",
                        Integer.class, normPlatform, jobId);
                if (existingCnt != null && existingCnt > 0) {
                    conflictHint = "该岗位已有 " + existingCnt + " 条历史一手情报，请核对新信息是否与既有记录存在冲突。";
                }
            } catch (Exception ignored) {}
        }

        String sourceType = optStr(args, "sourceType", M3DecisionModels.SOURCE_HR_CHAT);
        String title = optStr(args, "title", "");
        String summary = optStr(args, "summary", optStr(args, "content", ""));
        List<Map<String, Object>> items = new ArrayList<>();
        JSONArray rawItems = args.optJSONArray("items");
        if (rawItems != null) {
            for (int i = 0; i < rawItems.length(); i++) {
                JSONObject obj = rawItems.optJSONObject(i);
                if (obj == null) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("label", obj.optString("label", ""));
                m.put("fieldKey", obj.optString("fieldKey", "otherTerms"));
                m.put("value", obj.optString("value", ""));
                m.put("certainty", obj.optString("certainty", "UNCERTAIN"));
                m.put("selected", true);
                items.add(m);
            }
        }

        ProposalDto prop = proposalService.proposeJobIntel(
                sessionId, normPlatform, jobId, trackId, companyName, jobTitle,
                sourceType, title, summary, items,
                M3DecisionModels.sourceTypeLabel(sourceType) + " · 待本人确认",
                conflictHint
        );
        Map<String, Object> cardPayload = new LinkedHashMap<>();
        cardPayload.put("proposalId", prop.id());
        cardPayload.put("proposalType", prop.proposalType());
        cardPayload.put("title", prop.title());
        cardPayload.put("content", prop.summary());
        cardPayload.put("status", prop.status());
        cardPayload.put("payload", prop.payload());
        return new ToolOutcome(
                true,
                new JSONObject().put("proposalId", prop.id()).put("status", "PENDING_USER_CONFIRMATION").toString(),
                List.of(new AgentCard("JOB_INTEL_PROPOSAL", cardPayload)),
                null
        );
    }

    private ToolOutcome runOpenDeliverConfirm(JSONObject args, ChatRequest ctxReq) {
        String platform = ScoringModels.normalizePlatform(optStr(args, "platform", ctxReq != null ? ctxReq.platform() : "boss"));
        Long jobId = optLong(args, "jobId", ctxReq != null ? ctxReq.jobId() : null);
        if (jobId == null || jobId <= 0) {
            return new ToolOutcome(false, "{\"error\":\"缺少有效的岗位 ID\"}", List.of(), "缺少岗位 ID");
        }
        // 校验岗位真实存在且绝不触发任何自动投递
        String title = "";
        String company = "";
        if (toolFacade != null) {
            Map<String, Object> det = toolFacade.getJobDetail(null, platform, jobId, null,
                    ctxReq != null ? ctxReq.trackId() : null, INTERNAL_READ_CTX);
            Map<?, ?> jobMap = det.get("job") instanceof Map<?, ?> j
                    ? j
                    : (det.get("basic") instanceof Map<?, ?> b ? b : null);
            if (jobMap != null) {
                title = Objects.toString(jobMap.get("title"), "");
                company = Objects.toString(jobMap.get("company"), "");
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", "OPEN_DELIVER_CONFIRM");
        payload.put("platform", platform);
        payload.put("jobId", jobId);
        payload.put("jobTitle", title);
        payload.put("company", company);
        String routeSeg = ScoringModels.PLATFORM_JOB51.equals(platform) ? "51job" : platform;
        payload.put("href", "/" + routeSeg + "?jobId=" + jobId);
        return new ToolOutcome(
                true,
                new JSONObject().put("handoff", "OPEN_DELIVER_CONFIRM").put("platform", platform).put("jobId", jobId).toString(),
                List.of(new AgentCard("UI_HANDOFF", payload)),
                null
        );
    }

    private static JSONObject schema(Map<String, JSONObject> props) {
        JSONObject p = new JSONObject();
        props.forEach(p::put);
        return new JSONObject().put("type", "object").put("properties", p);
    }

    private static JSONObject prop(String type, String description) {
        return new JSONObject().put("type", type).put("description", description);
    }

    private static String preferUserStr(String userExplicit, JSONObject args, String key) {
        if (userExplicit != null && !userExplicit.isBlank()) return userExplicit.trim();
        return optStr(args, key, null);
    }

    private static Long preferUserLong(Long userExplicit, JSONObject args, String key) {
        if (userExplicit != null && userExplicit > 0) return userExplicit;
        return optLong(args, key, null);
    }

    private static String optStr(JSONObject o, String key, String fallback) {
        if (o != null && o.has(key) && !o.isNull(key)) {
            String v = o.optString(key, "").strip();
            if (!v.isEmpty()) return v;
        }
        return fallback;
    }

    private static Long optLong(JSONObject o, String key, Long fallback) {
        if (o != null && o.has(key) && !o.isNull(key)) {
            Object raw = o.opt(key);
            if (raw instanceof Number n && n.longValue() > 0) return n.longValue();
            if (raw instanceof String s && !s.isBlank()) {
                try {
                    long parsed = Long.parseLong(s.trim());
                    if (parsed > 0) return parsed;
                } catch (NumberFormatException ignore) {}
            }
        }
        return fallback;
    }
}
