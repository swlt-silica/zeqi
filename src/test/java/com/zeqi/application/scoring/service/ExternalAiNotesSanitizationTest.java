package com.zeqi.application.scoring.service;

import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.M3DecisionModels;
import com.zeqi.application.scoring.dto.Phase3Models;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobApplicationTrackerEntity;
import com.zeqi.application.scoring.entity.JobEvaluationEntity;
import com.zeqi.application.scoring.mapper.JobApplicationTrackerMapper;
import com.zeqi.application.scoring.mapper.JobEvaluationMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformJobAdapter;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.service.AiService;
import com.zeqi.application.service.BossService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ExternalAiNotesSanitizationTest {

    private static final String RAW_SENSITIVE_NOTES =
            "姓名：王小明，内推电话 13812345678，微信：wx_wangxiaoming，邮箱 wangxm@example.com，确认双休且年终 2 个月。";

    @Test
    void aiDeepAnalysisSanitizesCompanyUserNotesInStage1AndStage2Prompts() {
        BossJobDataEntity job = new BossJobDataEntity();
        job.setId(1L);
        job.setEncryptId("enc_1");
        job.setCompanyName("云溪科技");
        job.setJobName("高级产品经理");
        job.setSalary("25-35K");
        job.setLocation("上海");
        job.setJobDescription("负责 B 端产品规划与交付。");

        ScoringModels.PreferenceProfileDto profile = ScoringModels.PreferenceProfileDto.builder()
                .targetRoles(List.of("产品经理"))
                .coreSkills(List.of("SQL", "Axure"))
                .build();

        var snapshot = Phase3Models.CompanySnapshotDto.builder()
                .companyName("云溪科技")
                .userNotes(RAW_SENSITIVE_NOTES)
                .build();

        var research = new CompanyResearchService.CompanyResearchContext(
                "云溪科技", false, "none", false, 1,
                LocalDateTime.now(), LocalDateTime.now().plusDays(7),
                snapshot, List.of(), List.of(), List.of(), 0,
                RAW_SENSITIVE_NOTES, "company:云溪科技", "company:云溪科技"
        );

        JobEvaluationEntity eval = new JobEvaluationEntity();
        eval.setTotalScore(82.0);
        eval.setGrade("A");

        AiDeepAnalysisService svc = new AiDeepAnalysisService(null, null, null, null, null, null, null);
        Object localCtx = ReflectionTestUtils.invokeMethod(
                svc, "buildLocalContext", "boss", job, "boss:enc_1", profile, 1L, "具备 5 年产品规划经验");

        String stage1Prompt = ReflectionTestUtils.invokeMethod(
                AiDeepAnalysisService.class,
                "buildUserPrompt",
                job, profile, localCtx, research, JobIntelService.SanitizedIntelContext.empty()
        );
        assertNotNull(stage1Prompt);
        assertSanitized(stage1Prompt, "Stage 1 深度研判 Prompt");
        assertTrue(stage1Prompt.contains("确认双休且年终 2 个月"));

        String stage2Prompt = ReflectionTestUtils.invokeMethod(
                AiDeepAnalysisService.class,
                "buildInterviewPrepUserPrompt",
                job, profile, localCtx, eval, null, snapshot, List.of(), List.of(), RAW_SENSITIVE_NOTES
        );
        assertNotNull(stage2Prompt);
        assertSanitized(stage2Prompt, "Stage 2 面试攻略 Prompt");
        assertTrue(stage2Prompt.contains("确认双休且年终 2 个月"));
    }

    @Test
    void offerDecisionSanitizesTrackerUserNotesInNegotiationAndComparePrompts() {
        BossService bossService = mock(BossService.class);
        JobApplicationTrackerMapper trackerMapper = mock(JobApplicationTrackerMapper.class);
        JobEvaluationMapper evalMapper = mock(JobEvaluationMapper.class);

        BossJobDataEntity job = new BossJobDataEntity();
        job.setId(42L);
        job.setEncryptId("enc_42");
        job.setCompanyName("星河智算");
        job.setJobName("增长产品经理");
        job.setSalary("22-32K");
        job.setLocation("杭州");

        PlatformJobAdapter adapter = mock(PlatformJobAdapter.class);
        when(adapter.platform()).thenReturn(ScoringModels.PLATFORM_BOSS);
        when(adapter.getJobById(42L)).thenReturn(CanonicalJob.fromBossEntity(job));
        when(adapter.listAllJobs()).thenReturn(List.of(CanonicalJob.fromBossEntity(job)));

        JobApplicationTrackerEntity tracker = new JobApplicationTrackerEntity();
        tracker.setId(7L);
        tracker.setPlatform("boss");
        tracker.setJobKey(BossService.buildBossJobKey(job));
        tracker.setStage("OFFER");
        tracker.setSalaryNotes("HR 电话 13987654321，报价 28K*14");
        tracker.setUserNotes(RAW_SENSITIVE_NOTES);
        tracker.setUpdatedAt(LocalDateTime.now());
        when(trackerMapper.selectOne(any())).thenReturn(tracker);

        PlatformJobAdapterRegistry registry = new PlatformJobAdapterRegistry(List.of(adapter));
        OfferDecisionService service = new OfferDecisionService(null, trackerMapper, evalMapper, bossService);
        ReflectionTestUtils.setField(service, "adapterRegistry", registry);

        AtomicReference<String> negotiationPrompt = new AtomicReference<>();
        service.setLlmCallerForTesting((sys, usr, expectJson, timeout) -> {
            negotiationPrompt.set(usr);
            return new AiService.AiChatResult(
                    "{\"suggestedQuoteRange\":\"28-30K\",\"bottomLine\":\"26K\",\"alternativeTerms\":[],\"riskChecklist\":[],\"scriptSummary\":\"感谢认可\"}",
                    "test-model", "stop", 10, 10, 20, 100L
            );
        });

        var advice = service.generateAiNegotiationAdvice("boss", 42L, null);
        assertNotNull(advice);
        assertNotNull(negotiationPrompt.get());
        assertSanitized(negotiationPrompt.get(), "Offer 谈薪 Prompt");
        assertFalse(negotiationPrompt.get().contains("13987654321"), "薪资备注中的手机号必须脱敏");
        assertTrue(negotiationPrompt.get().contains("确认双休且年终 2 个月"));

        AtomicReference<String> comparePrompt = new AtomicReference<>();
        service.setLlmCallerForTesting((sys, usr, expectJson, timeout) -> {
            comparePrompt.set(usr);
            return new AiService.AiChatResult("### 1. 结论\n稳妥选择", "test-model", "stop", 10, 10, 20, 100L);
        });

        M3DecisionModels.OfferCompareRequest req = new M3DecisionModels.OfferCompareRequest();
        req.setUseAi(true);
        M3DecisionModels.OfferJobRef ref = new M3DecisionModels.OfferJobRef();
        ref.setPlatform("boss");
        ref.setJobId(42L);
        req.setItems(List.of(ref));

        var compare = service.compareOffers(req);
        assertNotNull(compare);
        assertNotNull(comparePrompt.get());
        assertSanitized(comparePrompt.get(), "多 Offer 对比 Prompt");
        assertTrue(comparePrompt.get().contains("确认双休且年终 2 个月"));
    }

    @Test
    void companyUserNotesUnlockObjectiveDimensionsWithoutWebSearchAndRejectRumors() {
        BossJobDataEntity job = new BossJobDataEntity();
        job.setId(2L);
        job.setEncryptId("enc_2");
        job.setCompanyName("云溪智造");
        job.setJobName("产线运营经理");
        job.setSalary("20-28K");
        job.setLocation("苏州");
        job.setJobDescription("负责智能制造产线交付与成本优化。");

        ScoringModels.PreferenceProfileDto profile = ScoringModels.PreferenceProfileDto.builder()
                .targetRoles(List.of("运营经理"))
                .coreSkills(List.of("产线管理", "成本优化"))
                .build();

        String factualNotes = "预算充足\n内推确认：刚完成 B 轮 2 亿元融资，核心产线预算到位；工业自动化行业同比增长 15%。";
        var research = new CompanyResearchService.CompanyResearchContext(
                "云溪智造", false, "none", false, 1,
                LocalDateTime.now(), LocalDateTime.now().plusDays(7),
                Phase3Models.CompanySnapshotDto.builder().companyName("云溪智造").userNotes(factualNotes).build(),
                List.of(), List.of(), List.of(), 0,
                factualNotes, "company:云溪智造", "company:云溪智造"
        );

        var supported = AiDeepAnalysisService.resolveSupportedExternalDims(research, JobIntelService.SanitizedIntelContext.empty());
        assertEquals(java.util.Set.of(ScoringModels.DIM_PROJECT_FUNDING, ScoringModels.DIM_INDUSTRY_OUTLOOK), supported);

        AiDeepAnalysisService svc = new AiDeepAnalysisService(null, null, null, null, null, null, null);
        Object localCtx = ReflectionTestUtils.invokeMethod(
                svc, "buildLocalContext", "boss", job, "boss:enc_2", profile, 1L, "具备 6 年产线运营经验");
        String prompt = ReflectionTestUtils.invokeMethod(
                AiDeepAnalysisService.class,
                "buildUserPrompt",
                job, profile, localCtx, research, JobIntelService.SanitizedIntelContext.empty()
        );
        assertNotNull(prompt);
        assertTrue(prompt.contains("第六节用户人工核实背调备注"));
        assertTrue(prompt.contains("project_funding"));
        assertTrue(prompt.contains("industry_outlook"));
        assertTrue(prompt.contains("预算充足"), "短中文首行人工备注不应被误脱敏为[已脱敏姓名]");
        assertFalse(prompt.contains("[已脱敏姓名]"));

        var dimsJson = new org.json.JSONObject()
                .put(ScoringModels.DIM_PROJECT_FUNDING, new org.json.JSONObject()
                        .put("status", "SCORED").put("score", 86).put("confidence", "MEDIUM").put("reason", "依据：人工核实备注，B 轮融资与预算到位"))
                .put(ScoringModels.DIM_INDUSTRY_OUTLOOK, new org.json.JSONObject()
                        .put("status", "SCORED").put("score", 84).put("confidence", "MEDIUM").put("reason", "依据：人工核实备注，工业自动化赛道增速 25%"));
        var guarded = AiDeepAnalysisService.parseAndGuardDimensions(dimsJson, false, supported);
        assertEquals(ScoringModels.STATUS_SCORED, guarded.get(ScoringModels.DIM_PROJECT_FUNDING).getStatus());
        assertEquals(ScoringModels.STATUS_SCORED, guarded.get(ScoringModels.DIM_INDUSTRY_OUTLOOK).getStatus());

        // 含传闻/疑问词或无关维度的人工备注绝不可解锁客观维度（包括“每月15号发薪”“要求3年汽车行业经验”“行业可能在下滑”）
        var rumorResearch = new CompanyResearchService.CompanyResearchContext(
                "云溪智造", false, "none", false, 1,
                LocalDateTime.now(), LocalDateTime.now().plusDays(7),
                Phase3Models.CompanySnapshotDto.builder().companyName("云溪智造").build(),
                List.of(), List.of(), List.of(), 0,
                "每月15号发薪，要求3年汽车行业经验，行业可能在下滑，听说融资或许快到位了", "company:云溪智造", "company:云溪智造"
        );
        var rumorSupported = AiDeepAnalysisService.resolveSupportedExternalDims(rumorResearch, JobIntelService.SanitizedIntelContext.empty());
        assertTrue(rumorSupported.isEmpty(), "每月发薪/行业经验/可能下滑等表述绝不可错误解锁客观维度");
        var guardedRumor = AiDeepAnalysisService.parseAndGuardDimensions(dimsJson, false, rumorSupported);
        assertEquals(ScoringModels.STATUS_UNKNOWN, guardedRumor.get(ScoringModels.DIM_PROJECT_FUNDING).getStatus());
        assertEquals(ScoringModels.STATUS_UNKNOWN, guardedRumor.get(ScoringModels.DIM_INDUSTRY_OUTLOOK).getStatus());

        // 面试考题补充与复盘笔记中的会议密码/测评 token 链接必须被行内清洗，且不破坏正常考题文本
        String sanitizedFocus = ReflectionTestUtils.invokeMethod(
                AiDeepAnalysisService.class,
                "sanitizeCustomFocusNote",
                "压力面演练，腾讯会议密码：654321，测评链接 token=abcd1234efgh，备考重点是渠道定价"
        );
        assertNotNull(sanitizedFocus);
        assertTrue(sanitizedFocus.contains("压力面演练"));
        assertTrue(sanitizedFocus.contains("渠道定价"));
        assertFalse(sanitizedFocus.contains("654321"));
        assertFalse(sanitizedFocus.contains("abcd1234efgh"));
    }

    private static void assertSanitized(String prompt, String label) {
        assertFalse(prompt.contains("王小明"), label + " 不得泄露姓名");
        assertFalse(prompt.contains("13812345678"), label + " 不得泄露手机号");
        assertFalse(prompt.contains("wx_wangxiaoming"), label + " 不得泄露微信号");
        assertFalse(prompt.contains("wangxm@example.com"), label + " 不得泄露邮箱");
    }
}
