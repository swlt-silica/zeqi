package com.zeqi.application.career;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.config.ZeQiRuntimeProperties;
import com.zeqi.application.scoring.dto.PlatformResumeModels.PlatformResumeFetchResult;
import com.zeqi.application.scoring.dto.ResumeModels;
import com.zeqi.application.scoring.dto.ResumeModels.UpdateResumeContentRequest;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.service.AiService;
import com.zeqi.application.scoring.mapper.*;
import com.zeqi.application.scoring.service.*;
import com.zeqi.worker.scheduler.PlatformMonitorCoordinator;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.sqlite.SQLiteDataSource;

import javax.tools.ToolProvider;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;

import static com.zeqi.application.career.CareerModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CareerMemoryTest {
    @TempDir Path temp;
    CareerStore store;
    CareerDossierService dossiers;
    AgentMemoryService memory;
    CareerFactSelectorService selector;
    CareerSnapshotService snapshots;
    UserResumeService resumes;
    JobTrackService tracks;
    PreferenceProfileService prefs;
    ResumeParserService parser;
    CareerMemoryController controller;
    SQLiteDataSource ds;
    private static final String TEXT = """
            # 运营简历
            ## 工作经历
            ### 青禾零售 · 店长（2020.01 - 2024.12）
            - 负责门店 8 人团队排班
            ## 教育背景
            经济管理本科
            """;

    @BeforeEach void setUp() {
        ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + temp.resolve("source.db"));
        new ScoringSchemaInitializer(ds).ensureSchema();
        var tx = new DataSourceTransactionManager(ds);
        var cfg = new MybatisConfiguration();
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(UserPreferenceProfileMapper.class);
        cfg.addMapper(JobTrackMapper.class);
        cfg.addMapper(UserResumeMapper.class);
        cfg.addMapper(JobEvaluationMapper.class);
        cfg.addMapper(PlatformExpectationBindingMapper.class);
        cfg.setEnvironment(new Environment("test", new SpringManagedTransactionFactory(), ds));
        var session = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(cfg));
        var profileMapper = session.getMapper(UserPreferenceProfileMapper.class);
        var resumeMapper = session.getMapper(UserResumeMapper.class);
        prefs = new PreferenceProfileService(profileMapper, null, null);
        ReflectionTestUtils.setField(prefs, "transactionManager", tx);
        ReflectionTestUtils.setField(prefs, "userResumeMapper", resumeMapper);
        tracks = new JobTrackService(session.getMapper(JobTrackMapper.class), prefs);
        ReflectionTestUtils.setField(tracks, "transactionManager", tx);
        ReflectionTestUtils.setField(tracks, "userResumeMapper", resumeMapper);
        ReflectionTestUtils.setField(tracks, "evaluationMapper", session.getMapper(JobEvaluationMapper.class));
        ReflectionTestUtils.setField(tracks, "expectationBindingMapper", session.getMapper(PlatformExpectationBindingMapper.class));
        store = new CareerStore(ds, new ObjectMapper(), tx,
                new DefaultListableBeanFactory().getBeanProvider(PlatformMonitorCoordinator.class));
        parser = new ResumeParserService(null, null);
        selector = new CareerFactSelectorService(store);
        memory = new AgentMemoryService(store, selector, parser);
        dossiers = new CareerDossierService(store, tracks, selector, null, null, null);
        snapshots = new CareerSnapshotService(store,dossiers);
        controller = new CareerMemoryController(store,dossiers,memory,selector,snapshots,
                new CareerFeedbackService(store),new CareerTransferService(store,dossiers,memory,selector,snapshots));
        var props = new ZeQiRuntimeProperties();
        props.setDataDir(temp.resolve("files").toString());
        resumes = new UserResumeService(resumeMapper, profileMapper, new ResumeDocumentExtractor(), parser, props);
        ReflectionTestUtils.setField(resumes, "transactionManager", tx);
        ReflectionTestUtils.setField(resumes, "careerMemory", memory);
    }

    private Profile profile(String stage) {
        return new Profile(stage, new Skills("巡店", "英语"),
                List.of(new Direction("运营实习", List.of("INTERN"), "PRIMARY"),
                        new Direction("门店管理", List.of("SOCIAL","CAMPUS"), "BACKUP")),
                List.of(new Salary("DAILY_CNY",180,250),new Salary("MONTHLY_K",8,14)), new Roadmap("投递", "面试"));
    }
    private EntryInput fact(String text, Scope scope, Long track) {
        return new EntryInput(Category.CAREER_FACT, "运营", text, "EPHEMERAL", track, scope,null,"","");
    }

    @Test void plannedTracksOnlyInheritCompatibleSalaryFloors() {
        prefs.saveProfile(PreferenceProfileDto.builder().targetRoles(List.of("区域经理"))
                .preferredJobNatures(List.of("SOCIAL")).expectedSalaryMinK(18).expectedSalaryMaxK(24)
                .hardFloorSalaryK(15).build());
        var baseline = tracks.ensureDefaultTrackExists();
        assertEquals(15, tracks.getProfileForTrack(baseline.getId()).getHardFloorSalaryK());
        dossiers.save(0, profile("方向调整"));
        var intern = dossiers.derive(1, 0);
        var regular = dossiers.derive(2, 1);
        assertNull(tracks.getProfileForTrack(intern.linkedTrackIds().getFirst()).getHardFloorSalaryK());
        assertNull(tracks.getProfileForTrack(regular.linkedTrackIds().getLast()).getHardFloorSalaryK());
        var mixed = tracks.createPlannedTrack("校招与实习", List.of("CAMPUS", "INTERN"), 16, 18);
        var ceilingOnly = tracks.createPlannedTrack("兼职运营", List.of("PART_TIME"), null, 12);
        var compatible = tracks.createPlannedTrack("销售主管", List.of("SOCIAL"), 15, 18);
        assertNull(tracks.getProfileForTrack(mixed.getId()).getHardFloorSalaryK());
        assertNull(tracks.getProfileForTrack(ceilingOnly.getId()).getHardFloorSalaryK());
        assertEquals(15, tracks.getProfileForTrack(compatible.getId()).getHardFloorSalaryK());
        assertEquals(15, tracks.getProfileForTrack(baseline.getId()).getHardFloorSalaryK());
    }

    @Test void invalidNatureReturnsBadRequestWithoutSaving() throws Exception {
        MockMvcBuilders.standaloneSetup(controller).build().perform(put("/api/career/dossier?revision=0")
                .header("X-ZeQi-Request","1").contentType("application/json")
                .content("""
                        {"targetDirections":[{"name":"运营","priority":"PRIMARY","preferredJobNatures":[null]}]}
                        """)).andExpect(status().isBadRequest());
        assertNull(dossiers.current());
        assertEquals(0, store.revision());
    }

    @Test void multilineEvidenceCanUseALaterAnchorButCannotCrossExperienceHeadings() {
        var source = new CareerFactSelectorService.Source(1L, "v1",
                "曾在青禾零售任职\n## 工作经历\n### 青禾零售\r\n- 负责排班\r\n- 带教新人\n### 另一家公司\n- 运营活动\n- 巡店");
        assertTrue(CareerFactSelectorService.containsEvidence(source,"青禾零售","- 负责排班\r\n- 带教新人"));
        assertTrue(CareerFactSelectorService.containsEvidence(source,"青禾零售\r\n- 负责排班","- 带教新人"));
        assertTrue(CareerFactSelectorService.containsEvidence(source,"","- 负责排班\r\n- 带教新人"));
        assertFalse(CareerFactSelectorService.containsEvidence(source,"青禾零售","- 运营活动\r\n- 巡店"));
        assertFalse(CareerFactSelectorService.containsEvidence(source,"青禾零售","带教新人\n### 另一家公司\n- 运营活动"));
    }

    @Test void explicitlyEditingPendingTextDoesNotTriggerAutomaticRejectionFilter() throws Exception {
        var removed = memory.save(0,null,fact("安排班次", Scope.ALL_RELATED, null));
        memory.reject(1,removed.id());
        var file = new MockMultipartFile("file","source.md","text/markdown",TEXT.getBytes(StandardCharsets.UTF_8));
        long master = resumes.uploadResume(file,"原稿",false,false).resume().getId();
        assertTrue(selector.entries().isEmpty(), "M3.5 上传母版不再自动拆成待确认碎卡");
        assertEquals(1, memory.extract(store.revision(), master));
        var pending = selector.entries().getFirst();
        var meta = pending.factMeta();
        var edit = new EntryInput(Category.CAREER_FACT, pending.title(), "安排班次", "PERMANENT", null,
                Scope.ALL_RELATED, meta.sourceResumeId(), meta.experienceAnchor(), meta.originalSnippet());
        var result = memory.save(store.revision(), pending.id(), edit);
        assertEquals(pending.id(), result.id());
        assertEquals("PROPOSED", result.status());
        assertEquals("安排班次", result.content());
        assertTrue(selector.select(null).usable().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void onlineSyncCompletesWithoutAutoSplittingProposedCards(boolean aiSuccess) throws Exception {
        resumes.setPlatformResumeProvidersForTesting(List.of(new PlatformResumeProvider() {
            public boolean supportsResumeSync(String platform) { return "boss".equals(platform); }
            public PlatformResumeFetchResult fetchOnlineResume(String platform) {
                return PlatformResumeFetchResult.success(platform,"ok","运营简历",TEXT,List.of());
            }
        }));
        parser.setLlmCallerForTesting((s,u,j,t) -> {
            if (!aiSuccess) throw new IllegalStateException("模拟 AI 服务不可用");
            return new AiService.AiChatResult("""
                    {"userDegree":"本科","yearsOfExperience":4,"suggestedTargetRoles":["运营"],
                     "coreSkills":["排班"],"summaryText":"负责门店排班"}
                    """, "local-test", "chat/completions", 10, 10, 20, 1L);
        });
        var result = resumes.syncPlatformOnlineResume("boss", true);
        assertTrue(result.success());
        assertEquals(aiSuccess ? ResumeModels.PARSE_AI_STRUCTURED : ResumeModels.PARSE_LOCAL_RULE,
                result.resume().getParseMode());
        assertTrue(selector.entries().isEmpty(), "在线简历同步不再自动生成待确认碎卡");
        assertEquals(0, store.revision());
        var ws = controller.workspace();
        assertEquals(1, ws.masters().size());
        assertEquals(result.resume().getId(), ws.masters().getFirst().id());
    }

    @Test void versionsLocksAndRealTrackDerivation() {
        assertNull(controller.workspace().current());
        dossiers.save(0, profile("第一版"));
        assertThrows(Conflict.class, () -> dossiers.save(0,profile("过期草稿")));
        dossiers.toggleLock(1, "stageSummary");
        assertThrows(Conflict.class, () -> dossiers.save(2,profile("不应覆盖")));
        dossiers.toggleLock(2, "stageSummary");
        dossiers.save(3,profile("改写"));
        assertEquals("第一版",dossiers.restoreVersion(4,1).profile().stageSummary());
        var d = dossiers.derive(5,0);
        var intern = tracks.getProfileForTrack(d.linkedTrackIds().getFirst());
        assertEquals(List.of("INTERN"),intern.getPreferredJobNatures());
        assertNull(intern.getExpectedSalaryMinK());
        var second = dossiers.derive(6,1);
        var regular = tracks.getProfileForTrack(second.linkedTrackIds().getLast());
        assertEquals(8,regular.getExpectedSalaryMinK());
        assertEquals(14,regular.getExpectedSalaryMaxK());
        assertEquals(List.of("SOCIAL","CAMPUS"),regular.getPreferredJobNatures());
        assertThrows(Conflict.class, () -> dossiers.derive(7,1));
        assertEquals(1,store.db.queryForObject("SELECT count(*) FROM user_career_dossier WHERE is_current=1", Integer.class));
    }

    @Test void uploadedFactsNeedConfirmationAndOnlyChangedEvidenceIsPaused() throws Exception {
        var file = new MockMultipartFile("file","sample.md","text/markdown",TEXT.getBytes(StandardCharsets.UTF_8));
        var upload = resumes.uploadResume(file,"简历",false,false);
        long master = upload.resume().getId();
        assertTrue(selector.entries().isEmpty());
        assertEquals(1, memory.extract(store.revision(), master));
        Entry pending = selector.entries().getFirst();
        assertEquals("PROPOSED",pending.status());
        assertEquals(Origin.RESUME_EXTRACTED,pending.factMeta().factOrigin());
        assertEquals(master,pending.factMeta().sourceResumeId());
        assertFalse(pending.factMeta().sourceResumeUpdatedAt().isBlank());
        assertTrue(pending.factMeta().experienceAnchor().contains("青禾零售"));
        assertTrue(selector.select(null).usable().isEmpty());
        memory.confirm(store.revision(),pending.id());
        assertEquals(1,selector.select(null).usable().size());
        assertEquals(0,memory.extract(store.revision(),master));
        resumes.updateResumeContent(master,UpdateResumeContentRequest.builder()
                .structuredMarkdown(TEXT.replace("本科","硕士")).build());
        assertEquals(1,selector.select(null).usable().size());
        resumes.updateResumeContent(master,UpdateResumeContentRequest.builder()
                .structuredMarkdown(TEXT.replace("8 人","5 人")).build());
        assertTrue(selector.select(null).usable().isEmpty());
        assertEquals(pending.id(),selector.select(null).needsRecheck().getFirst().id());
        var answer = new EntryInput(Category.CAREER_FACT,"培训","带教过 12 名新人",null,null,Scope.ALL_RELATED,
                master,"青禾零售","");
        var qa = memory.saveConfirmedAnswer(store.revision(),answer);
        assertEquals(Origin.QA_CONFIRMED,qa.factMeta().factOrigin());
        assertEquals(1,selector.select(null).usable().size());
        store.db.update("DELETE FROM user_resume WHERE id=?",master);
        assertEquals(2,selector.select(null).needsRecheck().size());
    }

    @Test void scopeLocksAndRejectionSurviveReimportAndRollback() {
        long track = tracks.ensureDefaultTrackExists().getId();
        Entry a = memory.save(0,null,fact("门店管理",Scope.TRACK_ONLY,track));
        assertEquals("PERMANENT",a.ttlTier());
        memory.save(1,null,fact("内部参与",Scope.PERSONAL_ONLY,null));
        assertTrue(selector.select(null).usable().isEmpty());
        assertTrue(selector.select(track+1).usable().isEmpty());
        assertEquals(1,selector.select(track).usable().size());
        assertThrows(IllegalArgumentException.class, () -> memory.save(2,null,fact("资料",Scope.TRACK_ONLY,-1L)));
        String snapshot = snapshots.create(2);
        memory.toggleLock(3,a.id());
        assertThrows(Conflict.class, () -> memory.reject(4,a.id()));
        assertThrows(Conflict.class, () -> memory.save(4,a.id(),fact("修改",Scope.ALL_RELATED,null)));
        memory.toggleLock(4,a.id());
        memory.reject(5,a.id());
        assertFalse(store.db.queryForObject("SELECT snapshot_json FROM agent_memory_snapshot WHERE id=?",
                String.class,snapshot).contains("门店管理"));
        assertEquals(1,snapshots.list().getFirst().itemCount());
        snapshots.restore(6,snapshot);
        assertTrue(selector.select(track).usable().isEmpty());
        var row = store.db.queryForMap("SELECT * FROM agent_memory_item WHERE id=?",a.id());
        assertEquals("",row.get("content"));
        assertEquals("{}",row.get("fact_meta_json"));
        assertEquals(64,row.get("content_fingerprint").toString().length());
        assertEquals(AgentMemoryService.fingerprint("门店 管理"),row.get("content_fingerprint"));
    }

    @Test void rejectedSuggestionDoesNotReturnAndSameCompanyRolesStaySeparate() throws Exception {
        String md = TEXT.replace("## 教育背景", "### 青禾零售 · 主管（2025.01 - 至今）\n- 负责门店 8 人团队排班\n## 教育背景");
        var file = new MockMultipartFile("file","roles.md","text/markdown",md.getBytes(StandardCharsets.UTF_8));
        long resumeId = resumes.uploadResume(file,"晋升经历",false,false).resume().getId();
        assertTrue(selector.entries().isEmpty());
        assertEquals(2, memory.extract(store.revision(), resumeId));
        var candidates = selector.entries();
        assertEquals(2,candidates.size());
        for (Entry e : candidates) memory.confirm(store.revision(),e.id());
        resumes.updateResumeContent(resumeId, UpdateResumeContentRequest.builder()
                .structuredMarkdown(md.replaceFirst("8 人","5 人")).build());
        var result = selector.select(null);
        assertEquals(1,result.usable().size());
        assertTrue(result.usable().getFirst().factMeta().experienceAnchor().contains("主管"));
        assertEquals(1,result.needsRecheck().size());
        assertTrue(result.needsRecheck().getFirst().factMeta().experienceAnchor().contains("店长"));
        String snapshot = snapshots.create(store.revision());
        memory.reject(store.revision(),result.usable().getFirst().id());
        snapshots.restore(store.revision(),snapshot);
        assertEquals(1,selector.entries().size(), "相同内容的另一段经历不能被误删");
        memory.extract(store.revision(),resumeId);
        assertTrue(selector.entries().stream().noneMatch(e -> e.title().contains("主管")));
        assertTrue(selector.entries().stream().anyMatch(e -> e.content().contains("5 人") && e.status().equals("PROPOSED")));
    }

    @Test void failedRollbackPreservesLockedDossierAndDoesNotCreateExtraSnapshots() {
        dossiers.save(0,profile("初版"));
        String first = snapshots.create(1);
        dossiers.save(2,profile("不能覆盖"));
        dossiers.toggleLock(3,"stageSummary");
        assertThrows(Conflict.class, () -> snapshots.restore(4,first));
        assertEquals("不能覆盖",dossiers.current().profile().stageSummary());
        assertEquals(4,store.revision());
        assertEquals(1,snapshots.list().size());
    }

    @Test void rollbackIsAtomicAndManualSnapshotsOutliveAutomaticRotation() {
        dossiers.save(0,profile("原档案"));
        var note = new EntryInput(Category.CAREER_CONCERN,"求职记录","首选通勤近", "STAGE",null,null,null,null,null);
        var saved = memory.save(1,null,note);
        assertNotNull(saved.reviewAfterAt());
        String backup = snapshots.create(2);
        dossiers.save(3,profile("新版"));
        memory.save(4,null,fact("临时增加",Scope.ALL_RELATED,null));
        snapshots.restore(5,backup);
        assertEquals("原档案",dossiers.current().profile().stageSummary());
        assertEquals(1,selector.entries().size());
        assertEquals(2,snapshots.list().size());
        assertThrows(Conflict.class,() -> snapshots.restore(5,backup));
        for(int i=0;i<21;i++) snapshots.restore(store.revision(),backup);
        assertEquals(21,snapshots.list().size());
        assertTrue(snapshots.list().stream().anyMatch(s -> s.id().equals(backup)));
        assertEquals(1,store.db.queryForObject("SELECT agent_enabled FROM agent_user_state",Integer.class));
    }

    @Test void localAccessAndWriteHeaderProtectCareerRoutes() throws Exception {
        var http = MockMvcBuilders.standaloneSetup(controller).build();
        http.perform(get("/api/career").with(r -> { r.setRemoteAddr("192.0.2.2");return r; })).andExpect(status().isForbidden());
        http.perform(get("/api/career")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        http.perform(post("/api/career/snapshots?revision=0")).andExpect(status().isForbidden());
        http.perform(post("/api/career/snapshots?revision=0").header("X-ZeQi-Request","1")).andExpect(status().isOk());
        http.perform(post("/api/career/snapshots?revision=0").header("X-ZeQi-Request","1")).andExpect(status().isConflict());
        assertEquals(1,snapshots.list().size());
    }

    @Test void pendingAndPersonalEntriesCannotBypassConfirmationAndDoNotReappearAfterRejection() throws Exception {
        var file = new MockMultipartFile("file","sample.md","text/markdown",TEXT.getBytes(StandardCharsets.UTF_8));
        long id = resumes.uploadResume(file,"简历",false,false).resume().getId();
        assertEquals(1, memory.extract(store.revision(), id));
        Entry offer = selector.entries().getFirst();
        var meta = offer.factMeta();
        var personal = new EntryInput(Category.CAREER_FACT,offer.title(),offer.content(),"PERMANENT",null,
                Scope.PERSONAL_ONLY,id,meta.experienceAnchor(),meta.originalSnippet());
        Entry edited = memory.save(store.revision(),offer.id(),personal);
        assertEquals("PROPOSED",edited.status());
        memory.confirm(store.revision(),offer.id());
        assertTrue(selector.select(null).usable().isEmpty());
        memory.reject(store.revision(),offer.id());
        assertEquals(0,memory.extract(store.revision(),id));
        assertTrue(selector.entries().isEmpty());
        assertThrows(IllegalArgumentException.class,() -> memory.save(store.revision(),null,
                fact(" ",Scope.ALL_RELATED,null)));
    }

    @Test void m35BulkDismissAiDraftSanitizationAndReadOnlyTrackPreview() throws Exception {
        prefs.saveProfile(PreferenceProfileDto.builder().targetRoles(List.of("电商主管"))
                .homeCity("南宁").preferredJobNatures(List.of("SOCIAL"))
                .expectedSalaryMinK(12).expectedSalaryMaxK(18).build());
        tracks.ensureDefaultTrackExists();

        String rawWithPhone = TEXT + "\n联系方式：13800138000，邮箱 demo@example.com\n";
        var file = new MockMultipartFile("file","ops.md","text/markdown",rawWithPhone.getBytes(StandardCharsets.UTF_8));
        long masterId = resumes.uploadResume(file,"电商主管母版",false,false).resume().getId();
        resumes.activateResume(masterId);

        // Bulk dismiss only removes PROPOSED, preserves ACTIVE facts and leaves rejection fingerprints
        var kept = memory.save(store.revision(), null, fact("双十一排班复盘", Scope.ALL_RELATED, null));
        assertEquals(1, memory.extract(store.revision(), masterId));
        assertEquals(2, selector.entries().size());
        assertEquals(1, memory.dismissAllPending(store.revision()));
        assertEquals(1, selector.entries().size());
        assertEquals(kept.id(), selector.entries().getFirst().id());
        assertEquals(0, memory.extract(store.revision(), masterId), "批量忽略后相同原句不再重复收录");

        // Workspace returns enriched tracks and active master preview
        var ws = controller.workspace();
        assertFalse(ws.aiConfigured());
        assertFalse(ws.tracks().isEmpty());
        var firstTrack = ws.tracks().getFirst();
        assertEquals("南宁", firstTrack.city());
        assertEquals(12, firstTrack.salaryMinK());
        assertEquals(18, firstTrack.salaryMaxK());
        assertEquals(1, ws.masters().size());
        assertTrue(ws.masters().getFirst().active());
        assertEquals("电商主管母版", ws.masters().getFirst().title());
        assertFalse(ws.masters().getFirst().summaryText().contains("## "), "预览摘要不应夹杂原始 Markdown 标题");
        assertFalse(ws.masters().getFirst().summaryText().contains("[已脱敏"), "本地预览不应露出脱敏占位符");

        // AI profile draft sanitizes resume before LLM call and does NOT auto-save to DB
        assertThrows(IllegalArgumentException.class, () -> dossiers.generateAiDraft(masterId));
        final String[] capturedPrompt = new String[1];
        dossiers.setLlmCallerForTesting((sys, usr, expectJson, timeout) -> {
            capturedPrompt[0] = usr;
            return new AiService.AiChatResult("""
                    {"stageSummary":"4年门店与运营管理经验，专注一线团队排班与日常经营。","strengths":"团队排班管理、新人带教、门店运营执行","gaps":"简历中暂未体现跨店复盘与数据量化成果"}
                    """, "mock-gpt", "chat/completions", 10, 10, 20, 1L);
        });
        assertTrue(controller.workspace().aiConfigured());
        long revBefore = store.revision();
        var draft = dossiers.generateAiDraft(masterId);
        assertEquals(revBefore, store.revision(), "AI 提炼仅生成草稿，不直接写库");
        assertNull(dossiers.current(), "用户未确认保存前不自动建档");
        assertFalse(capturedPrompt[0].contains("13800138000"), "外发前必须脱敏手机号");
        assertFalse(capturedPrompt[0].contains("demo@example.com"), "外发前必须脱敏邮箱");
        assertEquals(masterId, draft.sourceMasterId());
        assertTrue(draft.stageSummary().contains("运营管理"));
        assertTrue(draft.strengths().contains("排班"));
        assertEquals("mock-gpt", draft.modelUsed());
    }

    @Test void schemaAndCleanTemplateKeepNoPersonalRows() throws Exception {
        dossiers.save(0,profile("不应打包"));
        memory.save(1,null,fact("私有经历",Scope.ALL_RELATED,null));
        snapshots.create(2);
        var feedback = new CareerFeedbackService(store);
        feedback.delivery("boss",31L,1L,"12@2026-08-20T10:00");
        new ScoringSchemaInitializer(ds).ensureSchema();
        assertEquals(1,feedback.search("私有经历").size());
        String version = store.db.queryForObject("SELECT sqlite_version()",String.class);
        try (var check=ds.getConnection()) {
            var driver=check.getMetaData().getDriverVersion();
            assertTrue(driver.startsWith(version+"."),driver+" / "+version);
            System.out.println("Template tested on sqlite-jdbc "+driver+" / SQLite "+version);
        }
        var tool = ToolProvider.getSystemJavaCompiler();
        assertEquals(0,tool.run(null,null,null,"-encoding","UTF-8","-d",temp.toString(),"scripts/BuildCleanTemplateDb.java"));
        Path template = temp.resolve("template.db");
        try(var loader = new URLClassLoader(new URL[]{temp.toUri().toURL()},getClass().getClassLoader())) {
            loader.loadClass("BuildCleanTemplateDb").getMethod("main",String[].class)
                    .invoke(null,(Object)new String[]{temp.resolve("source.db").toString(),template.toString()});
        }
        try(var conn = DriverManager.getConnection("jdbc:sqlite:" + template); var stmt = conn.createStatement()) {
            for(String table : List.of("user_career_dossier","agent_memory_item","agent_memory_snapshot","agent_user_state","agent_event_log","agent_memory_fts")) {
                assertTrue(store.db.queryForObject("SELECT count(*) FROM " + table,Integer.class)>0);
                try(var rows=stmt.executeQuery("SELECT count(*) FROM " + table)) {
                    assertTrue(rows.next());
                    assertEquals(0,rows.getInt(1),table);
                }
            }
            try(var rows=stmt.executeQuery("SELECT count(*) FROM agent_memory_fts WHERE agent_memory_fts MATCH '私有经历'")) {
                assertTrue(rows.next());
                assertEquals(0,rows.getInt(1));
            }
            stmt.executeUpdate("INSERT INTO agent_memory_fts(item_id,title,content) VALUES ('test','检查','模板写入检查')");
            try(var rows=stmt.executeQuery("SELECT count(*) FROM agent_memory_fts WHERE agent_memory_fts MATCH '写入检查'")) {
                assertTrue(rows.next());
                assertEquals(1,rows.getInt(1));
            }
            stmt.executeUpdate("DELETE FROM agent_memory_fts");
            try(var rows=stmt.executeQuery("PRAGMA integrity_check")) {
                assertTrue(rows.next());
                assertEquals("ok",rows.getString(1));
            }
        }
    }
}
