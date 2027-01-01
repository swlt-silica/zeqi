package com.zeqi.application.scoring;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.entity.ZhilianJobDataEntity;
import com.zeqi.application.scoring.controller.ScoringController;
import com.zeqi.application.scoring.dto.Phase3Models.*;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.CompanyResearchCacheEntity;
import com.zeqi.application.scoring.entity.JobEvaluationEntity;
import com.zeqi.application.scoring.mapper.CompanyResearchCacheMapper;
import com.zeqi.application.scoring.mapper.JobEvaluationMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformJobAdapter;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.scoring.platform.ZhilianPlatformJobAdapter;
import com.zeqi.application.scoring.service.*;
import com.zeqi.application.service.AiService;
import com.zeqi.worker.zhilian.ZhiLian;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ZhilianCompanyCardResearchTest {

    private static final String SAMPLE_COMPANY_DETAIL_HTML = """
            <html><head><title>星河数科招聘</title></head><body>
            <script>window.__INITIAL_STATE__ = {
              "companyDetail": {
                "companyBase": {
                  "companyName": "星河数科科技有限公司",
                  "companyNumber": "CZ120160390",
                  "rootCompanyNumber": "CZ120160390",
                  "locateTime": "已入驻12年3个月",
                  "workTime": "09:00 ~ 18:00",
                  "breakTimeTag": "周末双休",
                  "overTimeWorkTag": "偶尔加班",
                  "interviewInviteCount": 1820,
                  "orgReliableDelivery": {
                    "source": "4.4",
                    "recommendContent": "智联 x 芝麻企业信用 联合认证",
                    "tagList": ["高新技术企业", "A级纳税人", "薪资水平全省同行前30%"]
                  }
                },
                "businessInformationData": {
                  "businessInformationData": {
                    "registeredName": "星河数科科技有限公司",
                    "epStatus": "存续（在营、开业、在册）",
                    "epType": "有限责任公司",
                    "createDate": "2014-06-18",
                    "registeredCapital": "5000万元人民币"
                  }
                },
                "tagModule": {
                  "brightSpotLabel": [{"value": "五险一金"}, {"value": "定期体检"}]
                },
                "companyInterview": { "items": [], "total": 47 },
                "companyAsks": { "items": [], "total": 12 }
              }
            };</script></body></html>
            """;

    private static final String SAMPLE_ZHIQ_HTML = """
            <html><head><title>星河数科科技有限公司—职Q</title></head><body>
            <script>window.__INITIAL_STATE__ = {
              "cid": "CZ120160390",
              "companyInfo": {
                "name": "星河数科科技有限公司",
                "orgNumber": "CZ120160390",
                "totalScore": 42,
                "reviewNum": 186,
                "interviewExpNum": 47,
                "questionNum": 12,
                "salaryNum": 65,
                "criterionPercentages": {
                  "环境氛围": 82,
                  "尊重员工": 88,
                  "薪资福利": 68,
                  "学习成长": 85
                }
              },
              "interviewExpInfo": {
                "interviewScore": 28,
                "totalCount": 47
              },
              "momentList": [
                {
                  "content": "团队氛围还不错，但年底交付阶段偶有加班，联系 13900139000 可了解内推",
                  "createdTime": "2026-10-12 10:00:00"
                },
                {
                  "content": "*******************",
                  "createdTime": "2026-09-01 10:00:00"
                }
              ],
              "interviewExpList": [
                {
                  "content": "两轮面试比较务实，重点问了业务漏斗拆解和数据库索引优化",
                  "difficulty": 3,
                  "resultType": 1,
                  "createdTime": "2026-12-10 09:00:00"
                },
                {
                  "content": "等待时间偏长，会议室等了一个多小时，部分外包岗存在严重加班",
                  "difficulty": 4,
                  "resultType": 2,
                  "createdTime": "2026-11-22 14:00:00"
                }
              ],
              "salaryList": [
                { "jobType": "Java开发工程师", "salaryRangeShow": "1.2万-2万", "salaryNum": 18 }
              ]
            };</script></body></html>
            """;

    @Test
    void candidateCompanyNumbersHandlesDirectBranchAndUrlInputs() {
        assertEquals(List.of("CZ120160390"),
                ZhilianCompanyCardFetcher.candidateCompanyNumbers(null, "CC120160390J40253045216", null));
        // 分支账号末位非 0 时优先尝试标准根企业号（末位归 0），再回退精确前缀
        assertEquals(List.of("CZ194746210", "CZ194746218"),
                ZhilianCompanyCardFetcher.candidateCompanyNumbers(null, "CC194746218J00235906414", null));
        assertEquals(List.of("CZL1524888250"),
                ZhilianCompanyCardFetcher.candidateCompanyNumbers(
                        "CZL1524888250", "CCL1524888250J40980901308", "https://www.zhaopin.com/jobdetail/CCL1524888250J40980901308.htm"));
    }

    @Test
    void parserSanitizesExcerptsRejectsMismatchedCompanyAndExtractsZhilianMetadata() {
        var cd = ZhilianCompanyCardFetcher.parseCompanyDetailHtml(SAMPLE_COMPANY_DETAIL_HTML, "星河数科科技有限公司");
        assertNotNull(cd);
        assertEquals("4.4", cd.reliableScore());
        assertEquals("存续（在营、开业、在册）", cd.businessStatus());
        assertEquals("09:00 ~ 18:00", cd.workTime());
        assertEquals("周末双休", cd.breakTimeTag());

        var zq = ZhilianCompanyCardFetcher.parseZhiQHtml(SAMPLE_ZHIQ_HTML, "星河数科科技有限公司");
        assertNotNull(zq);
        assertEquals(4.2, zq.overallRating());
        assertEquals(2.8, zq.interviewDifficulty());
        assertEquals(1, zq.reviewSamples().size(), "应跳过星号占位点评");
        assertFalse(zq.reviewSamples().getFirst().contains("13900139000"), "匿名点评中的手机号应先本地脱敏");
        assertEquals(2, zq.interviewSamples().size());
        assertTrue(zq.interviewSamples().get(0).contains("面试通过"));
        assertTrue(zq.interviewSamples().get(1).contains("面试未通过"));

        // 公司名不匹配时绝不串用他司数据
        assertNull(ZhilianCompanyCardFetcher.parseCompanyDetailHtml(SAMPLE_COMPANY_DETAIL_HTML, "完全无关的另一家公司"));
        assertNull(ZhilianCompanyCardFetcher.parseZhiQHtml(SAMPLE_ZHIQ_HTML, "完全无关的另一家公司"));

        // 智联列表与详情解析应同步提取 companyNumber
        Map<String, ZhilianJobDataEntity> listParsed = ZhiLian.parseSearchApiJson("""
                {"data":{"list":[{"number":"CC120160390J40253045216","name":"后端工程师","companyName":"星河数科科技有限公司","companyNumber":"CZ120160390","salary60":"1.5-2万"}]}}
                """);
        assertEquals("CZ120160390", listParsed.get("CC120160390J40253045216").getCompanyNumber());

        ZhiLian.ZhilianDetailDraft draft = ZhiLian.parseDetailInitialState("""
                {"jobDetail":{"detailedPosition":{"description":"负责后端开发"},"detailedCompany":{"companyNumber":"CZ120160390","companySize":"100-499人"}}}
                """);
        assertNotNull(draft);
        assertEquals("CZ120160390", draft.companyNumber());
    }

    @Test
    void zeroKeyResearchCachesZhilianCardAndFeedsStage1AndStage2Safely(@TempDir Path tempDir) {
        SqlSessionTemplate sql = initDb(tempDir);
        CompanyResearchCacheMapper cacheMapper = sql.getMapper(CompanyResearchCacheMapper.class);
        JobEvaluationMapper evalMapper = sql.getMapper(JobEvaluationMapper.class);

        WebSearchService webSearch = mock(WebSearchService.class);
        when(webSearch.isConfigured()).thenReturn(false);
        when(webSearch.getConfiguredProvider()).thenReturn(WebSearchService.PROVIDER_NONE);

        AtomicInteger httpCalls = new AtomicInteger();
        ZhilianCompanyCardFetcher fetcher = new ZhilianCompanyCardFetcher();
        fetcher.setTransportForTesting(url -> {
            httpCalls.incrementAndGet();
            if (url.contains("zq.zhaopin.com/companyDetail/CZ120160390")) return SAMPLE_ZHIQ_HTML;
            if (url.contains("www.zhaopin.com/companydetail/CZ120160390.htm")) return SAMPLE_COMPANY_DETAIL_HTML;
            return null;
        });

        CompanyResearchService researchService = new CompanyResearchService(cacheMapper, evalMapper, webSearch);
        researchService.setZhilianCompanyCardFetcherForTesting(fetcher);

        CompanyResearchService.PlatformCardHint hint = new CompanyResearchService.PlatformCardHint(
                ScoringModels.PLATFORM_ZHILIAN, "CZ120160390", "CC120160390J40253045216",
                "https://www.zhaopin.com/jobdetail/CC120160390J40253045216.htm");

        // 0-Key 下首次拉取成功并落入 14 天缓存
        CompanyResearchService.CompanyResearchContext ctx1 = researchService.getOrResearchCompany(
                "星河数科科技有限公司", "软件/IT服务", "北京", false, hint);
        assertFalse(ctx1.webSearchEnabled(), "0-Key 模式下 webSearchEnabled 应保持 false 以守住诚实未知护栏");
        assertFalse(ctx1.fromCache());
        assertNotNull(ctx1.snapshot().getPlatformCard());
        assertEquals("4.4", ctx1.snapshot().getPlatformCard().getReliableScore());
        assertEquals(4.2, ctx1.snapshot().getPlatformCard().getOverallRating());
        assertEquals(2, ctx1.evidences().size());
        assertEquals(2, httpCalls.get());

        // 二次读取命中 14 天缓存，0 次额外请求
        CompanyResearchService.CompanyResearchContext ctx2 = researchService.getOrResearchCompany(
                "星河数科科技有限公司", "软件/IT服务", "北京", false, hint);
        assertTrue(ctx2.fromCache());
        assertNotNull(ctx2.snapshot().getPlatformCard());
        assertEquals(2, httpCalls.get());

        // 0-Key 手动刷新：智联允许直采刷新，非智联继续提示未开启联网背调
        CompanyResearchService.RefreshResult refreshed = researchService.refreshCompanyResearch(
                "星河数科科技有限公司", "软件/IT服务", "北京", hint);
        assertTrue(refreshed.refreshed());
        assertEquals(4, httpCalls.get());
        assertThrows(IllegalStateException.class, () ->
                researchService.refreshCompanyResearch("星河数科科技有限公司", "软件/IT服务", "北京"));

        // Stage 1 与 Stage 2 深度研判：注入智联名片与面经，白名单放行真实职Q/智联链接、拦截伪造链接，且保持 project_funding/industry_outlook 为 UNKNOWN
        ZhilianJobDataEntity zEntity = new ZhilianJobDataEntity();
        zEntity.setId(501L);
        zEntity.setJobId("CC120160390J40253045216");
        zEntity.setJobTitle("中高级 Java 开发工程师");
        zEntity.setCompanyName("星河数科科技有限公司");
        zEntity.setCompanyNumber("CZ120160390");
        zEntity.setSalary("1.5-2万");
        zEntity.setLocation("北京·朝阳区");
        zEntity.setIndustry("软件/IT服务");
        zEntity.setCompanyScale("100-499人");
        zEntity.setFinancingStage("不需要融资");
        zEntity.setJobDescription("负责核心业务接口开发与数据库性能优化，熟悉 Spring Boot 与 MySQL。");
        zEntity.setJobLink("https://www.zhaopin.com/jobdetail/CC120160390J40253045216.htm");

        CanonicalJob canonical = ZhilianPlatformJobAdapter.toCanonical(zEntity);
        PlatformJobAdapter zhilianAdapter = mock(PlatformJobAdapter.class);
        when(zhilianAdapter.platform()).thenReturn(ScoringModels.PLATFORM_ZHILIAN);
        when(zhilianAdapter.getJobById(501L)).thenReturn(canonical);
        when(zhilianAdapter.listAllJobs()).thenReturn(List.of(canonical));
        PlatformJobAdapterRegistry registry = new PlatformJobAdapterRegistry(List.of(zhilianAdapter));

        PreferenceProfileService profileService = mock(PreferenceProfileService.class);
        Map<String, Double> equalWeights = new LinkedHashMap<>();
        for (String key : ScoringModels.ALL_DIMENSION_KEYS) {
            equalWeights.put(key, 10.0);
        }
        ScoringModels.PreferenceProfileDto profile = ScoringModels.PreferenceProfileDto.builder()
                .targetRoles(List.of("Java 后端开发"))
                .coreSkills(List.of("Java", "Spring Boot", "MySQL"))
                .homeCity("北京")
                .resumeText("5年 Java 后端研发经验，负责高并发交易与数据库优化。")
                .weights(equalWeights)
                .scoringRevision(1L)
                .profileInputHash("hash-1")
                .build();
        when(profileService.getOrCreateActiveProfile()).thenReturn(profile);

        AiDeepAnalysisService aiService = new AiDeepAnalysisService(
                null, null, null, profileService, evalMapper, researchService, webSearch);
        aiService.setAdapterRegistry(registry);

        List<String> capturedUserPrompts = new ArrayList<>();
        aiService.setLlmCallerForTesting((sys, user, expectJson, timeout) -> {
            capturedUserPrompts.add(user);
            if (capturedUserPrompts.size() == 1) {
                return new AiService.AiChatResult("""
                        {
                          "actionVerdict": "VERIFY",
                          "jobArchetype": "成熟软件企业核心后端岗",
                          "executiveVerdict": "技术栈匹配，职Q面经偏务实但需核实年底加班节奏。",
                          "scoreDeltaReason": "结合职Q名片与JD综合评估",
                          "dimensions": {
                            "role_skill_fit": {"status":"SCORED","score":84,"confidence":"HIGH","reason":"Java与MySQL匹配"},
                            "personal_growth_fit": {"status":"SCORED","score":76,"confidence":"MEDIUM","reason":"有性能优化空间"},
                            "salary_fit": {"status":"SCORED","score":78,"confidence":"MEDIUM","reason":"薪资符合预期"},
                            "location_fit": {"status":"SCORED","score":85,"confidence":"HIGH","reason":"北京朝阳通勤可达"},
                            "welfare_fit": {"status":"SCORED","score":72,"confidence":"MEDIUM","reason":"标称双休但职Q提及偶有加班"},
                            "role_coreness": {"status":"SCORED","score":75,"confidence":"MEDIUM","reason":"核心业务接口开发"},
                            "company_stability": {"status":"SCORED","score":82,"confidence":"HIGH","reason":"工商存续且靠谱分4.4"},
                            "job_freshness": {"status":"SCORED","score":80,"confidence":"MEDIUM","reason":"新近观测在招"},
                            "project_funding": {"status":"SCORED","score":90,"confidence":"HIGH","reason":"模型误打分应被护栏拦截"},
                            "industry_outlook": {"status":"SCORED","score":88,"confidence":"HIGH","reason":"模型误打分应被护栏拦截"}
                          },
                          "riskPenalty": 2,
                          "recommendReasons": ["技术匹配", "工商存续靠谱分4.4"],
                          "entryAngles": [{"jdNeed":"数据库优化","cvProof":"5年高并发数据库优化经验","pitchAngle":"突出慢SQL治理案例"}],
                          "gapMitigations": ["提前核实部门加班频次"],
                          "negotiationAnchor": "建议报价18-20K并确认年终结构",
                          "signals": {"vacancyDiagnosis":"在招","companyMatrixDiagnosis":"核心研发岗","skillGaps":[],"highlights":["双休"]},
                          "companySnapshot": {
                            "legalEntityName": "星河数科科技有限公司",
                            "businessSummary": "专注行业软件研发",
                            "fundingAndScale": "100-499人",
                            "reputationSummary": "靠谱分4.4，职Q 4.2分，偶有交付期加班"
                          },
                          "pros": ["双休与靠谱分较高"],
                          "cons": ["部分岗位年底有加班"],
                          "redFlags": [],
                          "evidences": [
                            {"dimension":"company_stability","title":"职Q真实链接","snippet":"评分4.2","url":"https://zq.zhaopin.com/companyDetail/CZ120160390"},
                            {"dimension":"company_stability","title":"模型编造链接","snippet":"假新闻","url":"https://fake.example.com/news/1"}
                          ],
                          "interviewQuestions": [{"category":"加班与绩效","question":"项目交付期加班频率如何？","purpose":"核实职Q点评提及的交付期加班"}],
                          "tailoredGreeting": "您好，看到贵司Java开发岗与我5年Spring Boot及数据库优化经验高度契合，期待交流。"
                        }
                        """, "", "mock-model", 100, 100, 200, 30L);
            }
            return new AiService.AiChatResult("""
                    {
                      "openingPitch": "5年Java后端与数据库优化背景开场白",
                      "predictedQuestions": [{"category":"核心技术","question":"结合项目谈数据库索引优化实战","whyAsked":"职Q面经高频提及数据库优化","answerStrategy":"用执行计划与慢查询指标作答"}],
                      "starScripts": [{"title":"高并发慢SQL治理","targetCompetency":"性能优化","situation":"交易峰值响应慢","task":"降低RT","action":"索引重构与分表","resultGuide":"[待补充真实耗时降幅]","avoidPitfall":"勿空谈理论"}],
                      "weaknessDefenses": [],
                      "reverseQuestions": [{"category":"加班与绩效","question":"团队平时与交付期的加班安排如何？","purpose":"核实职Q匿名反馈"}],
                      "salaryNegotiationScript": "结合市场水位沟通18-20K月薪结构。"
                    }
                    """, "", "mock-model", 100, 100, 200, 30L);
        });

        BossJobDataEntity view = canonical.toScoringView();
        JobEvaluationEntity eval = aiService.analyzeJob(ScoringModels.PLATFORM_ZHILIAN, view, null, null);
        assertNotNull(eval);
        assertTrue(capturedUserPrompts.get(0).contains("靠谱分：4.4"));
        assertTrue(capturedUserPrompts.get(0).contains("重点问了业务漏斗拆解和数据库索引优化"));

        AiDeepReportDto report = aiService.getAiReportForJob(ScoringModels.PLATFORM_ZHILIAN, 501L, null);
        assertTrue(report.isEvaluated());
        assertNotNull(report.getCompanySnapshot().getPlatformCard());
        assertEquals("4.4", report.getCompanySnapshot().getPlatformCard().getReliableScore());
        // 真实职Q与智联主页链接应通过白名单保留，伪造外链应被剔除
        assertTrue(report.getEvidences().stream().anyMatch(e -> "https://zq.zhaopin.com/companyDetail/CZ120160390".equals(e.getUrl())));
        assertTrue(report.getEvidences().stream().noneMatch(e -> "https://fake.example.com/news/1".equals(e.getUrl())));
        // 0-Key 下 project_funding 与 industry_outlook 必须继续保持 UNKNOWN
        assertEquals(ScoringModels.STATUS_UNKNOWN, report.getSummary().getDimensions().get(ScoringModels.DIM_PROJECT_FUNDING).getStatus());
        assertEquals(ScoringModels.STATUS_UNKNOWN, report.getSummary().getDimensions().get(ScoringModels.DIM_INDUSTRY_OUTLOOK).getStatus());

        // Stage 2 面试攻略应消费平台名片里的真实面经样本
        InterviewPrepPackDto prep = aiService.generateInterviewPrepForJob(ScoringModels.PLATFORM_ZHILIAN, 501L, true);
        assertNotNull(prep);
        assertEquals(2, capturedUserPrompts.size());
        assertTrue(capturedUserPrompts.get(1).contains("重点问了业务漏斗拆解和数据库索引优化"));
        assertTrue(capturedUserPrompts.get(1).contains("难度 2.8"));
    }

    @Test
    void readOnlyCachedCompanyResearchCoversZeroKeyNotesCrossPlatformShareAndExpiredFallback(@TempDir Path tempDir) throws Exception {
        SqlSessionTemplate sql = initDb(tempDir);
        CompanyResearchCacheMapper cacheMapper = sql.getMapper(CompanyResearchCacheMapper.class);
        JobEvaluationMapper evalMapper = sql.getMapper(JobEvaluationMapper.class);

        WebSearchService webSearch = mock(WebSearchService.class);
        when(webSearch.isConfigured()).thenReturn(false);
        when(webSearch.getConfiguredProvider()).thenReturn(WebSearchService.PROVIDER_NONE);

        AtomicInteger httpCalls = new AtomicInteger();
        ZhilianCompanyCardFetcher fetcher = new ZhilianCompanyCardFetcher();
        fetcher.setTransportForTesting(url -> {
            httpCalls.incrementAndGet();
            if (url.contains("zq.zhaopin.com/companyDetail/CZ120160390")) return SAMPLE_ZHIQ_HTML;
            if (url.contains("www.zhaopin.com/companydetail/CZ120160390.htm")) return SAMPLE_COMPANY_DETAIL_HTML;
            return null;
        });

        CompanyResearchService researchService = new CompanyResearchService(cacheMapper, evalMapper, webSearch);
        researchService.setZhilianCompanyCardFetcherForTesting(fetcher);

        // 1. 空白公司名拒绝
        assertThrows(IllegalArgumentException.class, () -> researchService.getCachedCompanyResearch("   ", "", ""));

        // 2. 0-Key 未命中缓存：零网络、零写库，返回空快照与能力标记
        var missBoss = researchService.getCachedCompanyResearch(
                "星河数科科技有限公司", "软件/IT服务", "北京·朝阳区",
                new CompanyResearchService.PlatformCardHint(ScoringModels.PLATFORM_BOSS, null, null, null));
        assertFalse(missBoss.hasCachedResearch());
        assertFalse(missBoss.cacheExpired());
        assertEquals(0, missBoss.cacheVersion());
        assertNull(missBoss.snapshot());
        assertTrue(missBoss.evidences().isEmpty());
        assertNull(missBoss.userNotes());
        assertFalse(missBoss.searchConfigured());
        assertFalse(missBoss.zhilianCardSupported());
        assertEquals(0, httpCalls.get());
        assertEquals(0L, cacheMapper.selectCount(null));

        // 3. 0-Key 仅保存人工背调备注（无联网缓存）：只读接口返回备注且保持 hasCachedResearch=false
        researchService.saveUserNotes("星河数科科技有限公司", "软件/IT服务", "北京", "内推确认：周末双休，核心研发团队");
        var notesOnly = researchService.getCachedCompanyResearch("星河数科科技有限公司", "软件/IT服务", "北京·海淀区");
        assertFalse(notesOnly.hasCachedResearch());
        assertNull(notesOnly.snapshot());
        assertEquals("内推确认：周末双休，核心研发团队", notesOnly.userNotes());
        assertNotNull(notesOnly.userNotesUpdatedAt());
        assertEquals(0, httpCalls.get());

        // 4. 写入公开缓存后：精确键命中完整快照与备注；跨平台缺行业键共享公开证据但严格隔离他行人工备注
        CompanyResearchService.PlatformCardHint zhilianHint = new CompanyResearchService.PlatformCardHint(
                ScoringModels.PLATFORM_ZHILIAN, "CZ120160390", "CC120160390J40253045216",
                "https://www.zhaopin.com/jobdetail/CC120160390J40253045216.htm");
        researchService.getOrResearchCompany("星河数科科技有限公司", "软件/IT服务", "北京", false, zhilianHint);
        assertEquals(2, httpCalls.get());

        var exactHit = researchService.getCachedCompanyResearch("星河数科科技有限公司", "软件/IT服务", "北京", zhilianHint);
        assertTrue(exactHit.hasCachedResearch());
        assertFalse(exactHit.cacheExpired());
        assertEquals(1, exactHit.cacheVersion());
        assertNotNull(exactHit.snapshot());
        assertNotNull(exactHit.snapshot().getPlatformCard());
        assertEquals("内推确认：周末双休，核心研发团队", exactHit.userNotes());
        assertEquals("内推确认：周末双休，核心研发团队", exactHit.snapshot().getUserNotes());
        assertTrue(exactHit.zhilianCardSupported());
        assertEquals(2, httpCalls.get(), "只读接口绝不可触发额外外网抓取");

        var sharedHit = researchService.getCachedCompanyResearch("星河数科科技", "", "北京·朝阳区");
        assertTrue(sharedHit.hasCachedResearch(), "缺行业/去公司后缀时应无歧义复用未过期公开背调缓存");
        assertFalse(sharedHit.cacheExpired());
        assertNotEquals(sharedHit.researchKey(), sharedHit.sourceResearchKey());
        assertNotNull(sharedHit.snapshot());
        assertNull(sharedHit.userNotes(), "跨平台共享缓存绝不可泄漏原精确行的人工背调备注");
        assertNull(sharedHit.snapshot().getUserNotes(), "快照内 userNotes 也必须按当前精确行覆盖清空");

        // 跨平台精确行单独写入备注后，仍可同时看到共享公开背调 + 当前行自己的备注
        researchService.saveUserNotes("星河数科科技", "", "北京", "另一方向自查备注");
        var sharedWithOwnNotes = researchService.getCachedCompanyResearch("星河数科科技", "", "北京");
        assertTrue(sharedWithOwnNotes.hasCachedResearch());
        assertEquals("另一方向自查备注", sharedWithOwnNotes.userNotes());
        assertEquals("另一方向自查备注", sharedWithOwnNotes.snapshot().getUserNotes());

        // 5. 精确行缓存过期且无未过期共享源时，保留历史快照预览并标明 cacheExpired=true
        cacheMapper.update(null, new UpdateWrapper<CompanyResearchCacheEntity>()
                .eq("research_key", exactHit.researchKey())
                .set("expires_at", LocalDateTime.now().minusDays(2)));
        var expiredFallback = researchService.getCachedCompanyResearch("星河数科科技有限公司", "软件/IT服务", "北京");
        assertTrue(expiredFallback.hasCachedResearch());
        assertTrue(expiredFallback.cacheExpired());
        assertEquals("内推确认：周末双休，核心研发团队", expiredFallback.userNotes());
        assertEquals(2, httpCalls.get());

        // 6. Controller 层只读端点：按 platform + jobId 自动补齐公司名与智联企业编号，空参数返回 400
        ZhilianJobDataEntity zEntity = new ZhilianJobDataEntity();
        zEntity.setId(501L);
        zEntity.setJobId("CC120160390J40253045216");
        zEntity.setJobTitle("Java 后端工程师");
        zEntity.setCompanyName("星河数科科技有限公司");
        zEntity.setCompanyNumber("CZ120160390");
        zEntity.setLocation("北京·朝阳区");
        zEntity.setIndustry("软件/IT服务");
        zEntity.setJobLink("https://www.zhaopin.com/jobdetail/CC120160390J40253045216.htm");

        PlatformJobAdapter zhilianAdapter = mock(PlatformJobAdapter.class);
        when(zhilianAdapter.platform()).thenReturn(ScoringModels.PLATFORM_ZHILIAN);
        when(zhilianAdapter.getJobById(501L)).thenReturn(ZhilianPlatformJobAdapter.toCanonical(zEntity));
        PlatformJobAdapterRegistry registry = new PlatformJobAdapterRegistry(List.of(zhilianAdapter));

        ScoringController controller = new ScoringController(
                null, null, null, null, null, null, null, null,
                webSearch, researchService, null, null, null, null, registry);

        var okResp = controller.getCompanyResearch(null, null, null, ScoringModels.PLATFORM_ZHILIAN, 501L, null, null, null);
        assertEquals(HttpStatus.OK, okResp.getStatusCode());
        assertNotNull(okResp.getBody());
        assertEquals(Boolean.TRUE, okResp.getBody().get("success"));
        assertEquals("星河数科科技有限公司", okResp.getBody().get("companyName"));
        assertEquals(Boolean.TRUE, okResp.getBody().get("hasCachedResearch"));
        assertEquals(Boolean.TRUE, okResp.getBody().get("cacheExpired"));
        assertEquals(Boolean.TRUE, okResp.getBody().get("zhilianCardSupported"));
        assertEquals("内推确认：周末双休，核心研发团队", okResp.getBody().get("userNotes"));

        var badResp = controller.getCompanyResearch("  ", null, null, null, null, null, null, null);
        assertEquals(HttpStatus.BAD_REQUEST, badResp.getStatusCode());
        assertNotNull(badResp.getBody());
        assertEquals(Boolean.FALSE, badResp.getBody().get("success"));

        // 7. 智联能力边界：非智联 URL 偶含 cz... 不得误判；缺候选 ID 的智联行不得误判；别名 zhaopin 正常归一化
        var bossWithCzUrl = researchService.getCachedCompanyResearch(
                "星河数科科技有限公司", "软件/IT服务", "北京",
                new CompanyResearchService.PlatformCardHint(
                        ScoringModels.PLATFORM_BOSS, null, "boss:abc",
                        "https://www.zhipin.com/job_detail/a3cz8f9e2b1d4c5a.html"));
        assertFalse(bossWithCzUrl.zhilianCardSupported(), "明确为 Boss 平台时不得因 URL 偶含 cz... 误判为支持智联名片");

        var idlessZhilian = researchService.getCachedCompanyResearch(
                "星河数科科技有限公司", "软件/IT服务", "北京",
                new CompanyResearchService.PlatformCardHint(
                        ScoringModels.PLATFORM_ZHILIAN, null, "row:999", ""));
        assertFalse(idlessZhilian.zhilianCardSupported(), "缺少可提取智联企业/岗位编号时不得误报 zhilianCardSupported=true");

        var aliasResp = controller.getCompanyResearch(null, null, null, "zhaopin", 501L, null, null, null);
        assertEquals(HttpStatus.OK, aliasResp.getStatusCode());
        assertEquals(Boolean.TRUE, aliasResp.getBody().get("zhilianCardSupported"));

        // 8. 即使已开启联网搜索，zhilianCardOnly=true 也绝不触发外部搜索引擎或大模型联网调用
        when(webSearch.isConfigured()).thenReturn(true);
        when(webSearch.getConfiguredProvider()).thenReturn(WebSearchService.PROVIDER_BOCHA);
        int beforeCalls = httpCalls.get();
        var zhilianOnlyResp = controller.refreshCompanyResearch(Map.of(
                "platform", "zhaopin",
                "jobId", "501",
                "zhilianCardOnly", true
        ));
        assertEquals(HttpStatus.OK, zhilianOnlyResp.getStatusCode());
        assertEquals(Boolean.TRUE, zhilianOnlyResp.getBody().get("success"));
        assertEquals(beforeCalls + 2, httpCalls.get(), "zhilianCardOnly=true 应正常执行免 Key 智联名片抓取");
        verify(webSearch, never()).search(anyString(), anyInt());
    }

    @Test
    void zhilianOnlyRefreshPreservesUnexpiredWebTtlRefreshesCardEvidenceAndNeverRevivesExpiredWebCache(@TempDir Path tempDir) throws Exception {
        SqlSessionTemplate sql = initDb(tempDir);
        CompanyResearchCacheMapper cacheMapper = sql.getMapper(CompanyResearchCacheMapper.class);
        JobEvaluationMapper evalMapper = sql.getMapper(JobEvaluationMapper.class);

        WebSearchService webSearch = mock(WebSearchService.class);
        when(webSearch.isConfigured()).thenReturn(false);
        when(webSearch.getConfiguredProvider()).thenReturn(WebSearchService.PROVIDER_NONE);

        ZhilianCompanyCardFetcher fetcher = new ZhilianCompanyCardFetcher();
        fetcher.setTransportForTesting(url -> {
            if (url.contains("zq.zhaopin.com/companyDetail/CZ120160390")) return SAMPLE_ZHIQ_HTML;
            if (url.contains("www.zhaopin.com/companydetail/CZ120160390.htm")) return SAMPLE_COMPANY_DETAIL_HTML;
            return null;
        });

        CompanyResearchService researchService = new CompanyResearchService(cacheMapper, evalMapper, webSearch);
        researchService.setZhilianCompanyCardFetcherForTesting(fetcher);

        CompanyResearchService.PlatformCardHint zhilianHint = new CompanyResearchService.PlatformCardHint(
                ScoringModels.PLATFORM_ZHILIAN, "CZ120160390", "CC120160390J40253045216",
                "https://www.zhaopin.com/jobdetail/CC120160390J40253045216.htm");

        // 1. 预置一条「仍有效（剩 5 天过期）」的联网背调缓存 + 旧同 URL 名片证据 + 人工备注
        String key = researchService.getCachedCompanyResearch("星河数科科技有限公司", "软件/IT服务", "北京").researchKey();
        LocalDateTime originalExpiresAt = LocalDateTime.now().plusDays(5).withNano(0);
        CompanySnapshotDto webSnap = CompanySnapshotDto.builder()
                .companyName("星河数科科技有限公司")
                .industry("软件/IT服务")
                .cityHint("北京")
                .businessSummary("旧联网主营摘要")
                .fundingAndScale("旧联网融资摘要")
                .reputationSummary("旧联网舆情摘要")
                .webSearchEnabled(true)
                .searchProvider(WebSearchService.PROVIDER_BOCHA)
                .build();
        List<EvidenceItemDto> oldEvidences = List.of(
                EvidenceItemDto.builder()
                        .title("联网新闻")
                        .url("https://news.example.com/xinghe")
                        .snippet("历史公开新闻摘要")
                        .verified(true)
                        .build(),
                EvidenceItemDto.builder()
                        .title("旧智联名片")
                        .url("https://zq.zhaopin.com/companyDetail/CZ120160390")
                        .snippet("旧名片摘要-应被覆盖")
                        .verified(true)
                        .build()
        );
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        CompanyResearchCacheEntity seed = new CompanyResearchCacheEntity();
        seed.setResearchKey(key);
        seed.setCompanyName("星河数科科技有限公司");
        seed.setIndustry("软件/IT服务");
        seed.setCityHint("北京");
        seed.setCacheVersion(1);
        seed.setSnapshotJson(mapper.writeValueAsString(webSnap));
        seed.setEvidencesJson(mapper.writeValueAsString(oldEvidences));
        seed.setRedFlagsJson("[]");
        seed.setUserNotes("人工备注：团队氛围不错");
        seed.setUserNotesUpdatedAt(LocalDateTime.now().minusDays(1));
        seed.setUpdatedAt(LocalDateTime.now().minusDays(9));
        seed.setExpiresAt(originalExpiresAt);
        cacheMapper.insert(seed);

        // 2. 联网缓存未过期时仅刷智联名片：保留联网摘要、保留原 expiresAt（绝不续期）、同 URL 证据更新为新名片、保留人工备注
        var mergedRes = researchService.refreshCompanyResearch("星河数科科技有限公司", "软件/IT服务", "北京", zhilianHint, true);
        assertTrue(mergedRes.refreshed());
        assertTrue(mergedRes.context().webSearchEnabled());
        assertEquals(originalExpiresAt, mergedRes.context().expiresAt(), "未过期联网缓存合并名片时必须保留原过期时间，不得续期");
        assertEquals("旧联网主营摘要", mergedRes.context().snapshot().getBusinessSummary());
        assertEquals("人工备注：团队氛围不错", mergedRes.context().userNotes());
        assertTrue(mergedRes.context().evidences().stream()
                .anyMatch(ev -> "https://news.example.com/xinghe".equals(ev.getUrl())));
        EvidenceItemDto refreshedCardEv = mergedRes.context().evidences().stream()
                .filter(ev -> "https://zq.zhaopin.com/companyDetail/CZ120160390".equals(ev.getUrl()))
                .findFirst()
                .orElseThrow();
        assertFalse("旧名片摘要-应被覆盖".equals(refreshedCardEv.getSnippet()),
                "同 URL 名片证据必须更新为本次新抓取摘要: " + refreshedCardEv.getSnippet());

        // 3. 将联网缓存标为已过期后再仅刷智联名片：绝不复活过期联网背调，降级为纯智联名片快照且保留人工备注
        cacheMapper.update(null, new UpdateWrapper<CompanyResearchCacheEntity>()
                .eq("research_key", key)
                .set("expires_at", LocalDateTime.now().minusDays(2)));
        var expiredRes = researchService.refreshCompanyResearch("星河数科科技有限公司", "软件/IT服务", "北京", zhilianHint, true);
        assertTrue(expiredRes.refreshed());
        assertFalse(expiredRes.context().webSearchEnabled(), "过期联网缓存绝不可因仅刷新智联名片而重新生效");
        assertEquals(WebSearchService.PROVIDER_NONE, expiredRes.context().searchProvider());
        assertNotNull(expiredRes.context().snapshot().getPlatformCard());
        assertFalse(expiredRes.context().evidences().stream()
                .anyMatch(ev -> "https://news.example.com/xinghe".equals(ev.getUrl())),
                "过期联网证据不得带入纯名片刷新结果");
        assertEquals("人工备注：团队氛围不错", expiredRes.context().userNotes(), "降级刷新纯名片时必须完整保留人工备注");
        verify(webSearch, never()).search(anyString(), anyInt());
    }

    @Test
    void researchBadgesAttachWithStrictNotesIsolationAndStandaloneCompanyEndpointsWork(@TempDir Path tempDir) throws Exception {
        SqlSessionTemplate sql = initDb(tempDir);
        CompanyResearchCacheMapper cacheMapper = sql.getMapper(CompanyResearchCacheMapper.class);
        JobEvaluationMapper evalMapper = sql.getMapper(JobEvaluationMapper.class);
        WebSearchService webSearch = mock(WebSearchService.class);
        when(webSearch.isConfigured()).thenReturn(false);
        when(webSearch.getConfiguredProvider()).thenReturn(WebSearchService.PROVIDER_NONE);

        CompanyResearchService researchService = new CompanyResearchService(cacheMapper, evalMapper, webSearch);
        ZhilianCompanyCardFetcher fetcher = new ZhilianCompanyCardFetcher();
        researchService.setZhilianCompanyCardFetcherForTesting(fetcher);

        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String keySoft = researchService.getCachedCompanyResearch("星河数科科技有限公司", "软件/IT服务", "北京").researchKey();
        CompanyResearchCacheEntity softCache = new CompanyResearchCacheEntity();
        softCache.setResearchKey(keySoft);
        softCache.setCompanyName("星河数科科技有限公司");
        softCache.setIndustry("软件/IT服务");
        softCache.setCityHint("北京");
        softCache.setCacheVersion(1);
        softCache.setSnapshotJson(mapper.writeValueAsString(CompanySnapshotDto.builder()
                .companyName("星河数科科技有限公司")
                .industry("软件/IT服务")
                .cityHint("北京")
                .webSearchEnabled(true)
                .searchProvider("BOCHA")
                .build()));
        softCache.setEvidencesJson(mapper.writeValueAsString(List.of(EvidenceItemDto.builder()
                .title("公开报道")
                .url("https://news.example.com/xinghe-risk")
                .snippet("存在频繁加班与拖欠绩效反馈")
                .verified(true)
                .build())));
        softCache.setRedFlagsJson(mapper.writeValueAsString(List.of(
                com.zeqi.application.scoring.dto.Phase3Models.RedFlagDto.builder()
                        .severity("HIGH")
                        .title("拖欠绩效与变相降薪")
                        .detail("多名员工反映年终奖延期发放")
                        .verified(true)
                        .build(),
                com.zeqi.application.scoring.dto.Phase3Models.RedFlagDto.builder()
                        .severity("MEDIUM")
                        .title("大小周频繁加班")
                        .detail("研发团队长期双休不稳")
                        .verified(true)
                        .build()
        )));
        softCache.setUserNotes("内推核实：研发部试用期打八折\n需重点核对年终条款");
        softCache.setUserNotesUpdatedAt(LocalDateTime.now().minusHours(2));
        softCache.setUpdatedAt(LocalDateTime.now().minusHours(1));
        softCache.setExpiresAt(LocalDateTime.now().plusDays(10));
        cacheMapper.insert(softCache);

        // 仅保存人工备注（无公开背调）的另一家公司
        researchService.saveUserNotes("清风智造有限公司", "智能制造", "杭州", "一面面试官沟通务实，双休明确");

        // 1. attachResearchBadges：精确键拿红牌+备注，跨平台缺行业拿公开红牌但不漏备注，异城严格隔离，无记录公司为 null
        var exactItem = ScoringModels.RecommendationItemDto.builder()
                .id(1L).companyName("星河数科科技有限公司").industry("软件/IT服务").location("北京·海淀区").build();
        var sharedItem = ScoringModels.RecommendationItemDto.builder()
                .id(2L).companyName("星河数科科技").industry("").location("北京·朝阳区").build();
        var diffCityItem = ScoringModels.RecommendationItemDto.builder()
                .id(3L).companyName("星河数科科技").industry("软件/IT服务").location("上海·浦东新区").build();
        var notesOnlyItem = ScoringModels.RecommendationItemDto.builder()
                .id(4L).companyName("清风智造有限公司").industry("智能制造").location("杭州·滨江区").build();
        var cleanItem = ScoringModels.RecommendationItemDto.builder()
                .id(5L).companyName("从未查过的公司").industry("互联网").location("深圳").build();

        researchService.attachResearchBadges(List.of(exactItem, sharedItem, diffCityItem, notesOnlyItem, cleanItem));

        assertNotNull(exactItem.getCompanyResearchBadge());
        assertEquals(2, exactItem.getCompanyResearchBadge().getRedFlagCount());
        assertEquals(1, exactItem.getCompanyResearchBadge().getHighRiskCount());
        assertEquals(2, exactItem.getCompanyResearchBadge().getRedFlagHighlights().size());
        assertTrue(exactItem.getCompanyResearchBadge().isHasUserNotes());
        assertTrue(exactItem.getCompanyResearchBadge().getUserNotesPreview().contains("试用期打八折"));
        assertFalse(exactItem.getCompanyResearchBadge().getUserNotesPreview().contains("\n"));

        assertNotNull(sharedItem.getCompanyResearchBadge());
        assertEquals(2, sharedItem.getCompanyResearchBadge().getRedFlagCount(), "跨平台缺行业应无歧义复用未过期公开背调红牌");
        assertFalse(sharedItem.getCompanyResearchBadge().isHasUserNotes(), "跨平台列表徽章绝不可泄漏他行人工备注");
        assertNull(sharedItem.getCompanyResearchBadge().getUserNotesPreview());

        assertNull(diffCityItem.getCompanyResearchBadge(), "不同城市公司必须严格隔离，不得误挂预警");

        assertNotNull(notesOnlyItem.getCompanyResearchBadge());
        assertEquals(0, notesOnlyItem.getCompanyResearchBadge().getRedFlagCount());
        assertTrue(notesOnlyItem.getCompanyResearchBadge().isHasUserNotes());
        assertTrue(notesOnlyItem.getCompanyResearchBadge().getUserNotesPreview().contains("双休明确"));

        assertNull(cleanItem.getCompanyResearchBadge(), "无背调预警且无备注的公司保持 null 零噪音");

        // 2. 同公司出现第二条不同行业缓存时，缺行业岗位出现歧义 -> 停止盲目共享红牌
        String keyEdu = researchService.getCachedCompanyResearch("星河数科科技有限公司", "教育培训", "北京").researchKey();
        CompanyResearchCacheEntity eduCache = new CompanyResearchCacheEntity();
        eduCache.setResearchKey(keyEdu);
        eduCache.setCompanyName("星河数科科技有限公司");
        eduCache.setIndustry("教育培训");
        eduCache.setCityHint("北京");
        eduCache.setCacheVersion(1);
        eduCache.setSnapshotJson(mapper.writeValueAsString(CompanySnapshotDto.builder()
                .companyName("星河数科科技有限公司").industry("教育培训").cityHint("北京")
                .webSearchEnabled(true).searchProvider("BOCHA").build()));
        eduCache.setEvidencesJson(softCache.getEvidencesJson());
        eduCache.setRedFlagsJson("[]");
        eduCache.setUpdatedAt(LocalDateTime.now().minusMinutes(30));
        eduCache.setExpiresAt(LocalDateTime.now().plusDays(10));
        cacheMapper.insert(eduCache);

        var ambiguousItem = ScoringModels.RecommendationItemDto.builder()
                .id(6L).companyName("星河数科科技").industry("").location("北京").build();
        researchService.attachResearchBadges(List.of(ambiguousItem));
        assertNull(ambiguousItem.getCompanyResearchBadge(), "同城存在多个行业公开缓存时，缺行业岗位不得歧义误挂红牌");

        // 3. listRecentCompanyResearches：按最新时间倒序返回，并支持按公司名过滤变体
        var allRecent = researchService.listRecentCompanyResearches(10, null);
        assertEquals(3, allRecent.size());
        var xingheVariants = researchService.listRecentCompanyResearches(10, "星河数科科技");
        assertEquals(2, xingheVariants.size());

        // 4. ScoringController 独立「查一家公司」端点：自动补齐唯一智联企业号、返回 recent 与跨平台本地岗位聚合
        ZhilianJobDataEntity zEntity = new ZhilianJobDataEntity();
        zEntity.setId(601L);
        zEntity.setJobId("CC120160390J40253045216");
        zEntity.setJobTitle("Java 后端工程师");
        zEntity.setCompanyName("星河数科科技有限公司");
        zEntity.setCompanyNumber("CZ120160390");
        zEntity.setSalary("20-30K");
        zEntity.setLocation("北京·朝阳区");
        zEntity.setIndustry("软件/IT服务");
        zEntity.setDeliveryStatus("已投递");
        zEntity.setJobLink("https://www.zhaopin.com/jobdetail/CC120160390J40253045216.htm");

        PlatformJobAdapter zhilianAdapter = mock(PlatformJobAdapter.class);
        when(zhilianAdapter.platform()).thenReturn(ScoringModels.PLATFORM_ZHILIAN);
        when(zhilianAdapter.listAllJobs()).thenReturn(List.of(ZhilianPlatformJobAdapter.toCanonical(zEntity)));

        PlatformJobAdapter wpinAdapter = mock(PlatformJobAdapter.class);
        when(wpinAdapter.platform()).thenReturn(ScoringModels.PLATFORM_WPIN);
        when(wpinAdapter.listAllJobs()).thenReturn(List.of(
                com.zeqi.application.scoring.platform.CanonicalJob.builder()
                        .platform(ScoringModels.PLATFORM_WPIN)
                        .id(701L)
                        .jobKey("wpin:701")
                        .companyName("星河数科科技")
                        .jobName("海外实施工程师")
                        .salary("5000美元/月")
                        .location("新加坡")
                        .recruitmentStatus("已下线")
                        .deliveryStatus("未投递")
                        .build()
        ));

        PlatformJobAdapterRegistry registry = mock(PlatformJobAdapterRegistry.class);
        when(registry.find(anyString())).thenReturn(java.util.Optional.empty());
        when(registry.find(ScoringModels.PLATFORM_ZHILIAN)).thenReturn(java.util.Optional.of(zhilianAdapter));
        when(registry.find(ScoringModels.PLATFORM_WPIN)).thenReturn(java.util.Optional.of(wpinAdapter));

        ScoringController controller = new ScoringController(
                null, null, null, null, null, null, null, null, webSearch, researchService, null, null, null, null, registry);

        var lookupResp = controller.getCompanyResearch("星河数科科技", "", "北京", null, null, null, null, null);
        assertEquals(200, lookupResp.getStatusCode().value());
        assertEquals(Boolean.TRUE, lookupResp.getBody().get("zhilianCardSupported"),
                "独立查公司命中本机唯一智联企业号时应自动开启免 Key 智联名片支持");

        var recentResp = controller.listRecentCompanyResearches(10, "星河数科");
        assertEquals(200, recentResp.getStatusCode().value());
        assertEquals(2, recentResp.getBody().get("total"));

        var localJobsResp = controller.listLocalCompanyJobs("星河数科科技", null);
        assertEquals(200, localJobsResp.getStatusCode().value());
        assertEquals(2, localJobsResp.getBody().get("totalCount"));
        assertEquals(1, localJobsResp.getBody().get("activeCount"));
        assertEquals(1, localJobsResp.getBody().get("closedCount"));
        assertEquals(1, localJobsResp.getBody().get("deliveredCount"));
        assertEquals(25.0, localJobsResp.getBody().get("salaryMedianK"),
                "外聘网外币月薪不得混入国内人民币月薪中位统计");

        var blankResp = controller.listLocalCompanyJobs("   ", null);
        assertEquals(400, blankResp.getStatusCode().value());
    }

    @Test
    @SuppressWarnings("unchecked")
    void companyLookupIsolatesIndustryExactEntityBadgesDedupClosedOverseasSortingAndOverviewSkip(@TempDir Path tempDir) throws Exception {
        SqlSessionTemplate sqlSession = initDb(tempDir);
        CompanyResearchCacheMapper cacheMapper = sqlSession.getMapper(CompanyResearchCacheMapper.class);
        JobEvaluationMapper evalMapper = sqlSession.getMapper(JobEvaluationMapper.class);

        WebSearchService webSearch = mock(WebSearchService.class);
        when(webSearch.isConfigured()).thenReturn(false);
        when(webSearch.getConfiguredProvider()).thenReturn(WebSearchService.PROVIDER_NONE);

        CompanyResearchService researchService = new CompanyResearchService(
                cacheMapper, evalMapper, webSearch);
        ZhilianCompanyCardFetcher fetcher = mock(ZhilianCompanyCardFetcher.class);
        researchService.setZhilianCompanyCardFetcherForTesting(fetcher);

        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        // 1. 回归 C3 + C2：同城同行业同时存在「甲乙科技」（高危）与「甲乙科技有限公司」，以及近似别家公司「甲乙科技传媒有限公司」
        CompanyResearchCacheEntity exactRisk = new CompanyResearchCacheEntity();
        exactRisk.setResearchKey(researchService.getCachedCompanyResearch("甲乙科技", "软件/IT服务", "北京").researchKey());
        exactRisk.setCompanyName("甲乙科技");
        exactRisk.setIndustry("软件/IT服务");
        exactRisk.setCityHint("北京");
        exactRisk.setCacheVersion(1);
        exactRisk.setSnapshotJson(mapper.writeValueAsString(CompanySnapshotDto.builder()
                .companyName("甲乙科技").industry("软件/IT服务").cityHint("北京")
                .webSearchEnabled(true).searchProvider("BOCHA").build()));
        exactRisk.setEvidencesJson(mapper.writeValueAsString(List.of(EvidenceItemDto.builder()
                .title("公开报道").url("https://news.example.com/ab").snippet("欠薪预警").verified(true).build())));
        exactRisk.setRedFlagsJson(mapper.writeValueAsString(List.of(
                com.zeqi.application.scoring.dto.Phase3Models.RedFlagDto.builder()
                        .severity("HIGH").title("拖欠工资").detail("公开仲裁").verified(true).build())));
        exactRisk.setUpdatedAt(LocalDateTime.now().minusMinutes(10));
        exactRisk.setExpiresAt(LocalDateTime.now().plusDays(10));
        cacheMapper.insert(exactRisk);

        CompanyResearchCacheEntity aliasRow = new CompanyResearchCacheEntity();
        aliasRow.setResearchKey(researchService.getCachedCompanyResearch("甲乙科技有限公司", "软件/IT服务", "北京").researchKey());
        aliasRow.setCompanyName("甲乙科技有限公司");
        aliasRow.setIndustry("软件/IT服务");
        aliasRow.setCityHint("北京");
        aliasRow.setCacheVersion(1);
        aliasRow.setSnapshotJson(mapper.writeValueAsString(CompanySnapshotDto.builder()
                .companyName("甲乙科技有限公司").industry("软件/IT服务").cityHint("北京")
                .webSearchEnabled(true).searchProvider("BOCHA").build()));
        aliasRow.setEvidencesJson(exactRisk.getEvidencesJson());
        aliasRow.setRedFlagsJson("[]");
        aliasRow.setUpdatedAt(LocalDateTime.now().minusMinutes(20));
        aliasRow.setExpiresAt(LocalDateTime.now().plusDays(10));
        cacheMapper.insert(aliasRow);

        researchService.saveUserNotes("甲乙科技传媒有限公司", "广告传媒", "上海", "别家近似公司备注");

        // C3：查询无行业「甲乙科技」，详情与列表徽章必须一致优先精确同名命中高危预警
        var detail = researchService.getCachedCompanyResearch("甲乙科技", "", "北京");
        assertEquals(1, detail.redFlags().size());
        var listItem = ScoringModels.RecommendationItemDto.builder()
                .id(11L).companyName("甲乙科技").industry("").location("北京·朝阳区").build();
        researchService.attachResearchBadges(List.of(listItem));
        assertNotNull(listItem.getCompanyResearchBadge(), "列表徽章不得漏掉详情已展示的高危预警");
        assertEquals(1, listItem.getCompanyResearchBadge().getHighRiskCount());

        // C2：模糊搜索保留近似公司；exactEntity=true 仅返回同主体（排除「甲乙科技传媒有限公司」）
        var fuzzyRecent = researchService.listRecentCompanyResearches(10, "甲乙科技", false);
        assertEquals(3, fuzzyRecent.size());
        var strictRecent = researchService.listRecentCompanyResearches(10, "甲乙科技", true);
        assertEquals(2, strictRecent.size());
        assertTrue(strictRecent.stream().noneMatch(it -> it.companyName().contains("传媒")));

        // 2. 回归 C1 + C5 + C6 + C7 + C8 + C9
        ZhilianJobDataEntity zSoft = new ZhilianJobDataEntity();
        zSoft.setId(801L);
        zSoft.setJobId("CC200000001J0001");
        zSoft.setJobTitle("后端开发");
        zSoft.setCompanyName("甲乙科技");
        zSoft.setCompanyNumber("CZ200000001");
        zSoft.setSalary("10-20K");
        zSoft.setLocation("北京·海淀区");
        zSoft.setIndustry("金融");
        zSoft.setDeliveryStatus("未投递");
        zSoft.setJobLink("https://www.zhaopin.com/jobdetail/CC200000001J0001.htm");

        // 同 jobKey 历史重复行（C7）
        var zSoftCanonNew = ZhilianPlatformJobAdapter.toCanonical(zSoft);
        zSoftCanonNew.setLastSeenAt(LocalDateTime.of(2026, 12, 31, 10, 0));
        var zSoftCanonOld = ZhilianPlatformJobAdapter.toCanonical(zSoft);
        zSoftCanonOld.setId(800L);
        zSoftCanonOld.setSalary("40-50K");
        zSoftCanonOld.setLastSeenAt(LocalDateTime.of(2026, 12, 20, 10, 0));

        // 同智联平台上的新加坡海外岗（C8：不得混入国内人民币月薪中位数）
        var zOverseas = com.zeqi.application.scoring.platform.CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_ZHILIAN)
                .id(802L)
                .jobKey("CC200000001J0002")
                .companyName("甲乙科技")
                .companyNumber("CZ200000001")
                .jobName("新加坡运维")
                .salary("30-40K")
                .location("新加坡")
                .industry("软件/IT服务")
                .deliveryStatus("未投递")
                .lastSeenAt(LocalDateTime.of(2026, 12, 31, 9, 0))
                .build();

        // 上海教育岗位（C5：校验 industryCities 不乱拼北京）
        var zShanghaiEdu = com.zeqi.application.scoring.platform.CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_ZHILIAN)
                .id(803L)
                .jobKey("CC200000001J0003")
                .companyName("甲乙科技")
                .companyNumber("CZ200000001")
                .jobName("教研专家")
                .salary("10-20K")
                .location("上海·徐汇区")
                .industry("教育")
                .deliveryStatus("未投递")
                .lastSeenAt(LocalDateTime.of(2026, 12, 31, 8, 0))
                .build();

        // 额外构造 31 条更新的未投未星标在招岗 + 1 条更旧的已投岗 + 1 条更旧的已星标岗（验证 C9 截取前 30 条不挤掉已投/星标）
        List<com.zeqi.application.scoring.platform.CanonicalJob> zAll = new ArrayList<>();
        zAll.add(zSoftCanonOld);
        zAll.add(zSoftCanonNew);
        zAll.add(zOverseas);
        zAll.add(zShanghaiEdu);
        zAll.add(com.zeqi.application.scoring.platform.CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_ZHILIAN).id(850L).jobKey("old-delivered")
                .companyName("甲乙科技").companyNumber("CZ200000001").jobName("旧已投岗")
                .salary("10-20K").location("北京").industry("软件/IT服务")
                .deliveryStatus("已投递").lastSeenAt(LocalDateTime.of(2026, 12, 1, 8, 0)).build());
        zAll.add(com.zeqi.application.scoring.platform.CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_ZHILIAN).id(851L).jobKey("old-starred")
                .companyName("甲乙科技").companyNumber("CZ200000001").jobName("旧星标岗")
                .salary("10-20K").location("北京").industry("软件/IT服务")
                .deliveryStatus("未投递").lastSeenAt(LocalDateTime.of(2026, 12, 2, 8, 0)).build());
        for (int i = 0; i < 31; i++) {
            zAll.add(com.zeqi.application.scoring.platform.CanonicalJob.builder()
                    .platform(ScoringModels.PLATFORM_ZHILIAN).id(900L + i).jobKey("fresh-" + i)
                    .companyName("甲乙科技").companyNumber("CZ200000001").jobName("新岗-" + i)
                    .salary("10-20K").location("北京").industry("软件/IT服务")
                    .deliveryStatus("未投递").lastSeenAt(LocalDateTime.of(2026, 12, 31, 12, 0).plusMinutes(i)).build());
        }

        // C6 + Blocker #3：央国企已过报名截止 + 招聘状态停招 + 用户手动确认停招(user_archived=1) 均须计入 closedCount；
        // 久未见软收起(user_archived=2) 保留在 activeCount；已网申/已沟通均须计入 deliveredCount 并优先排序
        var soeExpired = com.zeqi.application.scoring.platform.CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_SOE).id(990L).jobKey("soe-expired")
                .companyName("甲乙科技").jobName("央国企截止岗")
                .observationStatus(com.zeqi.application.service.BossService.OBS_CLOSED_CONFIRMED)
                .recruitmentStatus("已过报名截止")
                .deliveryStatus("已网申").lastSeenAt(LocalDateTime.of(2026, 12, 31, 18, 0)).build();
        var bossStopped = com.zeqi.application.scoring.platform.CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_BOSS).id(991L).jobKey("boss-stopped")
                .companyName("甲乙科技").jobName("停招测试岗")
                .recruitmentStatus("已停招")
                .deliveryStatus("未投递").lastSeenAt(LocalDateTime.of(2026, 12, 31, 18, 0)).build();
        var bossHardManualClosed = com.zeqi.application.scoring.platform.CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_BOSS).id(992L).jobKey("boss-manual-closed")
                .companyName("甲乙科技").jobName("手动确认停招岗")
                .observationStatus(com.zeqi.application.service.BossService.OBS_ACTIVE)
                .recruitmentStatus("在招")
                .userArchived(com.zeqi.application.service.BossService.ARCHIVE_MANUAL_CLOSED)
                .deliveryStatus("未投递").lastSeenAt(LocalDateTime.of(2026, 12, 31, 18, 0)).build();
        var bossStaleFolded = com.zeqi.application.scoring.platform.CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_BOSS).id(993L).jobKey("boss-stale-folded")
                .companyName("甲乙科技").jobName("久未见软收起岗")
                .observationStatus(com.zeqi.application.service.BossService.OBS_ACTIVE)
                .recruitmentStatus("在招")
                .userArchived(com.zeqi.application.service.BossService.ARCHIVE_STALE_FOLDED)
                .deliveryStatus("已沟通").lastSeenAt(LocalDateTime.of(2026, 12, 31, 18, 0)).build();

        PlatformJobAdapter zhilianAdapter = mock(PlatformJobAdapter.class);
        when(zhilianAdapter.platform()).thenReturn(ScoringModels.PLATFORM_ZHILIAN);
        when(zhilianAdapter.listAllJobs()).thenReturn(zAll);

        PlatformJobAdapter soeAdapter = mock(PlatformJobAdapter.class);
        when(soeAdapter.platform()).thenReturn(ScoringModels.PLATFORM_SOE);
        when(soeAdapter.listAllJobs()).thenReturn(List.of(soeExpired));

        PlatformJobAdapter bossAdapter = mock(PlatformJobAdapter.class);
        when(bossAdapter.platform()).thenReturn(ScoringModels.PLATFORM_BOSS);
        when(bossAdapter.listAllJobs()).thenReturn(List.of(bossStopped, bossHardManualClosed, bossStaleFolded));

        PlatformJobAdapterRegistry registry = mock(PlatformJobAdapterRegistry.class);
        when(registry.find(anyString())).thenReturn(java.util.Optional.empty());
        when(registry.find(ScoringModels.PLATFORM_ZHILIAN)).thenReturn(java.util.Optional.of(zhilianAdapter));
        when(registry.find(ScoringModels.PLATFORM_SOE)).thenReturn(java.util.Optional.of(soeAdapter));
        when(registry.find(ScoringModels.PLATFORM_BOSS)).thenReturn(java.util.Optional.of(bossAdapter));

        com.zeqi.application.scoring.service.StarredJobService starredService =
                mock(com.zeqi.application.scoring.service.StarredJobService.class);
        when(starredService.loadStarredTimeMap(anyString())).thenReturn(Map.of());
        when(starredService.loadStarredTimeMap(ScoringModels.PLATFORM_ZHILIAN))
                .thenReturn(Map.of("old-starred", LocalDateTime.of(2026, 12, 30, 10, 0)));

        ScoringController controller = new ScoringController(
                null, null, null, null, null, null, null, null, webSearch, researchService, null, null, null, null, registry);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "starredJobService", starredService);

        // C1：同名不同行业（服装纺织 vs 本机只有金融/软件/教育）不得匹配智联企业号
        var diffIndResp = controller.getCompanyResearch("甲乙科技", "服装纺织", "北京", null, null, null, null, null);
        assertEquals(Boolean.FALSE, diffIndResp.getBody().get("zhilianCardSupported"),
                "同名异业不得匹配本机其他行业的智联企业号");
        var sameIndResp = controller.getCompanyResearch("甲乙科技", "软件/IT服务", "北京", null, null, null, null, null);
        assertEquals(Boolean.TRUE, sameIndResp.getBody().get("zhilianCardSupported"));

        // C6 + C7 + C8 + C9 + C5 + Blocker #3
        var localResp = controller.listLocalCompanyJobs("甲乙科技", null);
        Map<String, Object> body = localResp.getBody();
        assertNotNull(body);
        // 智联 36 条（37 去重 1） + 央国企 1 + Boss 3 = 40
        assertEquals(40, body.get("totalCount"), "同 jobKey 历史行必须先去重再计数");
        assertEquals(37, body.get("activeCount"), "久未见软收起(user_archived=2)应保留在招统计，不冒充停招");
        assertEquals(3, body.get("closedCount"), "央国企截止、已停招与手动确认停招(user_archived=1)均须归入已停招");
        assertEquals(3, body.get("deliveredCount"), "已投递、已网申、已沟通均须纳入全平台已投统计");
        assertEquals(15.0, body.get("salaryMedianK"), "国内平台上的新加坡海外岗不得拉高国内人民币月薪中位数");

        Map<String, List<String>> industryCities = (Map<String, List<String>>) body.get("industryCities");
        assertEquals(List.of("上海"), industryCities.get("教育"), "行业快捷按钮应映射到实际存在的城市");
        assertEquals(List.of("北京"), industryCities.get("金融"));

        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        assertEquals(30, items.size());
        assertEquals("boss-stale-folded", items.get(0).get("jobKey"), "在招且已沟通岗位应按全平台已投口径排在前列");
        assertEquals("old-delivered", items.get(1).get("jobKey"), "在招且已投岗位应排在前列不被截断");
        assertEquals("old-starred", items.get(2).get("jobKey"), "在招且已星标岗位应紧随已投排在第三位不被截断");

        // C12：首页 listPlatformUndeliveredForOverview 不得在各平台查询阶段重复调 attachResearchBadges
        CompanyResearchService spyResearch = mock(CompanyResearchService.class);
        com.zeqi.application.service.BossService bossServiceMock = mock(com.zeqi.application.service.BossService.class);
        PreScreenScoringService preScreenMock = mock(PreScreenScoringService.class);
        when(preScreenMock.isRescoringInProgress(anyLong())).thenReturn(false);
        when(preScreenMock.rescoreJobsConsistent(anyString(), any(), anyLong()))
                .thenReturn(new PreScreenScoringService.RescoreSummary(0, 0, 0, false));
        com.zeqi.application.scoring.service.BossRecommendationService recService =
                new com.zeqi.application.scoring.service.BossRecommendationService(
                        bossServiceMock, mock(PreferenceProfileService.class), preScreenMock, evalMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(recService, "companyResearchService", spyResearch);
        BossJobDataEntity sampleJob = new BossJobDataEntity();
        sampleJob.setId(1L);
        sampleJob.setEncryptId("e1");
        sampleJob.setCompanyName("甲乙科技");
        sampleJob.setJobName("Java工程师");
        sampleJob.setDeliveryStatus("未投递");
        var overviewResult = recService.listPlatformUndeliveredForOverview(
                ScoringModels.PLATFORM_BOSS,
                null,
                List.of(sampleJob),
                List.of(),
                Map.of(),
                ScoringModels.PreferenceProfileDto.builder().build()
        );
        assertEquals(1, overviewResult.getItems().size());
        verify(spyResearch, never()).attachResearchBadges(anyList());
    }

    private static SqlSessionTemplate initDb(Path tempDir) {
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + tempDir.resolve("zhilian-card.db").toAbsolutePath().toString().replace('\\', '/'));
        new ScoringSchemaInitializer(ds).ensureSchema();
        MybatisConfiguration config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(CompanyResearchCacheMapper.class);
        config.addMapper(JobEvaluationMapper.class);
        config.setEnvironment(new Environment("test", new SpringManagedTransactionFactory(), ds));
        return new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(config));
    }
}
