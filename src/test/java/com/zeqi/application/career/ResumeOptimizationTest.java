package com.zeqi.application.career;

import com.zeqi.application.scoring.dto.ResumeModels.*;
import com.zeqi.application.scoring.controller.ResumeController;
import com.zeqi.application.scoring.service.*;
import com.zeqi.application.service.AiService;
import com.zeqi.application.service.BossService;
import com.zeqi.application.entity.BossJobDataEntity;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.zeqi.application.career.CareerModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ResumeOptimizationTest {
    @TempDir Path temp;
    private final CareerMemoryTest env = new CareerMemoryTest();
    private UserResumeService resumes;
    private ResumeTailorService engine;
    private ResumeController api;
    private long master;
    private static final String MD = """
            # 运营
            ## 工作经历
            ### 青禾零售 · 店长（2020.01 - 2024.12）
            - 协助安排 8 名员工的班次
            - 参与季度活动
            ### 南枝百货 · 主管（2025.01 - 至今）
            - 核对优惠券的使用情况
            ## 教育背景
            城市学院 · 本科
            """;

    @BeforeEach void start() throws Exception {
        env.temp = temp;
        env.setUp();
        resumes = env.resumes;
        master = resumes.createBlankResume(CreateBlankResumeRequest.builder().title("运营").structuredMarkdown(MD).build()).resume().getId();
        engine = new ResumeTailorService(resumes,null,null);
        ReflectionTestUtils.setField(engine,"memory",env.memory);
        ReflectionTestUtils.setField(engine,"factSelector",env.selector);
        ReflectionTestUtils.setField(engine,"jobTrackService",env.tracks);
        var jobs = mock(BossService.class);
        BossJobDataEntity job = new BossJobDataEntity();
        job.setId(20L);
        job.setCompanyName("湖畔商业");
        job.setJobName("门店运营");
        job.setJobDescription("负责日常门店运营、团队带教，安排一线员工班次");
        when(jobs.getBossJobById(20L)).thenReturn(job);
        ReflectionTestUtils.setField(engine,"bossService",jobs);
        ReflectionTestUtils.setField(resumes,"bossService",jobs);
        api = new ResumeController(resumes);
        ReflectionTestUtils.setField(api,"resumeTailorService",engine);
        engine.setLlmCaller((s,u,j,t)->reply(new JSONObject().put("tailoredSummary","有门店排班经验")
                .put("tailoredGreeting","您好，我有零售门店经验。")));
    }

    private static AiService.AiChatResult reply(JSONObject obj) {
        return new AiService.AiChatResult(obj.toString(),"offline","stop",1,1,2,1L);
    }

    private static String point(String prompt) {
        String json = prompt.lines().filter(l->l.startsWith("可改写要点：")).findFirst().orElseThrow();
        return new JSONArray(json.substring(json.indexOf('['))).getJSONObject(0).getString("sourceId");
    }

    private VersionAction version(long id) {
        return new VersionAction(resumes.getResumeDetail(id).resume().getUpdatedAt(),null,null,null,null,null,null,null);
    }

    @Test void candidateIsNotDeliverableAndRollbackRestoresWholeVersionAfterRestart() throws Exception {
        long track = env.tracks.ensureDefaultTrackExists().getId();
        var request = TailorResumeRequest.builder().platform("boss").jobId(20L).trackId(track).build();
        var first = engine.tailorResume(master,request);
        long id = first.getSavedResumeId();
        assertNull(resumes.findTailoredResumeForJob("boss",20L,track));
        assertTrue(resumes.getResumeDetail(id).resume().isHasPendingCandidate());
        var old = version(id);
        assertEquals(409,api.tailorResume(master,TailorResumeRequest.builder().jobId(20L).platform("boss")
                .trackId(track).build()).getStatusCode().value(),"已有候选稿时旧页面缺版本必须拒绝");
        assertEquals(old,version(id));
        assertEquals(0,env.store.db.queryForObject("SELECT count(*) FROM agent_event_log WHERE event_type='RESUME_ACCEPTED'",Integer.class));
        var a = resumes.changeTailored(id,"accept",old);
        assertEquals(1,env.store.db.queryForObject("SELECT count(*) FROM agent_event_log WHERE event_type='RESUME_ACCEPTED'",Integer.class));
        assertEquals(id,resumes.findTailoredResumeForJob("boss",20L,track).getId());
        assertThrows(ResumeVersionConflictException.class,()->resumes.changeTailored(id,"discard",old));
        var copy = resumes.changeTailored(id,"copy",version(id));
        assertFalse(copy.resume().isDefaultForJob());
        assertEquals(id,copy.resume().getCopyOfResumeId());
        assertEquals(id,resumes.findTailoredResumeForJob("boss",20L,track).getId());
        assertEquals(409,api.updateResumeContent(id,UpdateResumeContentRequest.builder().expectedUpdatedAt(old.expectedUpdatedAt())
                .structuredMarkdown("过时文本").build()).getStatusCode().value());
        resumes.renderMarkdownToBossImage(id);
        var edited = resumes.updateResumeContent(id,UpdateResumeContentRequest.builder().expectedUpdatedAt(version(id).expectedUpdatedAt())
                .structuredMarkdown(a.draft().getStructuredMarkdown()+"\n- 已核对的手改").summaryText("手改开场白").build());
        engine.setLlmCaller((s,u,j,t)->{
            assertTrue(u.contains("已核对的手改"));
            return reply(new JSONObject().put("tailoredSummary","新版简介").put("tailoredGreeting","第二版开场白"));
        });
        var tag=UserResumeService.deliveryRevisionTag(resumes.findTailoredResumeForJob("boss",20L,track));
        var second = engine.tailorResume(master,request);
        assertEquals(tag,UserResumeService.deliveryRevisionTag(resumes.findTailoredResumeForJob("boss",20L,track)));
        assertEquals(id,second.getSavedResumeId());
        assertEquals("手改开场白",resumes.findTailoredResumeForJob("boss",20L,track).getSummaryText());
        assertEquals(edited.draft().getStructuredMarkdown(),resumes.getResumeDetail(id).draft().getStructuredMarkdown());
        var accepted = resumes.changeTailored(id,"accept",version(id));
        assertNotEquals(tag,UserResumeService.deliveryRevisionTag(resumes.findTailoredResumeForJob("boss",20L,track)));
        assertTrue(accepted.resume().isImagePredatesSuggestion());
        assertEquals("第二版开场白",accepted.summaryText());
        assertEquals(409,api.versionAction(id,"rollback",old).getStatusCode().value());
        var restore = version(id);
        env.setUp();
        var result = env.resumes.changeTailored(id,"rollback",restore);
        assertEquals(edited.draft().getStructuredMarkdown(),result.draft().getStructuredMarkdown());
        assertEquals("手改开场白",result.summaryText());
        assertEquals(first.getTailoredSummary(),result.tailorReport().getTailoredSummary());
        assertEquals(first.getUsedFactIds(),result.tailorReport().getUsedFactIds());
        assertTrue(result.resume().isImagePredatesSuggestion());
        assertFalse(result.resume().isCanRollback());
        assertEquals(result.draft().getStructuredMarkdown(),Files.readString(env.resumes.resolveReadableFile(id).path()));
    }

    @Test void generatedMasterCannotReenterMemoryOrRatingAndGeneralAndDirectionUseSeparateRecords() throws Exception {
        long track = env.tracks.ensureDefaultTrackExists().getId();
        var general = engine.tailorResume(master,TailorResumeRequest.builder().mode("GENERAL").build());
        long id=general.getSavedResumeId();
        resumes.changeTailored(id,"accept",version(id));
        var generated = resumes.changeTailored(id,"master",version(id));
        assertEquals("AI_OPTIMIZED",generated.resume().getGeneratedOrigin());
        assertEquals(master,generated.resume().getParentResumeId());
        long derived=generated.resume().getId();
        assertThrows(IllegalArgumentException.class,()->env.memory.extract(env.store.revision(),derived));
        env.memory.onMasterParsed(derived,generated.draft());
        assertTrue(env.selector.entries().isEmpty());
        assertFalse(env.selector.masters().stream().anyMatch(m->m.id()==derived));
        assertEquals("AI_OPTIMIZED",resumes.duplicateResume(derived,null).resume().getGeneratedOrigin());
        var direction = engine.tailorResume(master,TailorResumeRequest.builder().mode("TRACK").trackId(track).build());
        assertNotEquals(id,direction.getSavedResumeId());
        assertEquals("通用优化",resumes.getResumeDetail(id).resume().getTargetJobStatusLabel());
        assertEquals("方向优化",resumes.getResumeDetail(direction.getSavedResumeId()).resume().getTargetJobStatusLabel());
        assertEquals(direction.getSavedResumeId(),engine.tailorResume(master,TailorResumeRequest.builder().mode("TRACK")
                .trackId(track).workspaceId(direction.getSavedResumeId()).expectedUpdatedAt(version(direction.getSavedResumeId()).expectedUpdatedAt()).build()).getSavedResumeId());
        var another = engine.tailorResume(master,TailorResumeRequest.builder().mode("GENERAL").fromMaster(true).build());
        assertEquals(id,another.getSavedResumeId());
        assertEquals(general.getBaseMarkdown(),another.getBaseMarkdown());
    }

    @Test void answersUseServerRevisionAndAreSavedOnlyAfterExplicitConfirmation() throws Exception {
        engine.setLlmCaller((s,u,j,t)->{
            String id=point(u);
            var root=new JSONObject().put("tailoredSummary","门店运营");
            if (u.contains("ANSWER：")) {
                assertTrue(u.contains("负责培训新人"));
                root.put("rewriteSuggestions",new JSONArray().put(new JSONObject().put("sourceId",id)
                        .put("suggestedRewrite","协助安排 8 名员工的班次，负责培训新人")
                        .put("evidenceIds",List.of(id,"ANSWER"))));
            } else {
                var qs=new JSONArray();
                for(int n=0;n<4;n++) qs.put(new JSONObject().put("sourceId",id).put("question","问题"+n).put("reason","核对职责"));
                root.put("followUpQuestions",qs);
            }
            return reply(root);
        });
        var request=TailorResumeRequest.builder().mode("GENERAL").build();
        var first=engine.tailorResume(master,request);
        assertEquals(3,first.getFollowUpQuestions().size());
        var q=first.getFollowUpQuestions().getFirst();
        long id=first.getSavedResumeId();
        request.setWorkspaceId(id);
        request.setExpectedUpdatedAt(version(id).expectedUpdatedAt());
        request.setQuestionId(q.id());
        request.setAnswer("负责培训新人");
        var result=engine.tailorResume(master,request);
        assertTrue(result.getTailoredMarkdown().contains("负责培训新人"));
        assertTrue(env.selector.entries().isEmpty());
        var detail=resumes.getResumeDetail(id);
        long rev=detail.resume().getPendingCandidate().getCareerRevision();
        var confirm=new VersionAction(detail.resume().getUpdatedAt(),null,null,null,q.id(),"ALL_RELATED",null,rev);
        assertEquals(200,api.versionAction(id,"fact",confirm).getStatusCode().value());
        assertEquals(409,api.versionAction(id,"fact",confirm).getStatusCode().value());
        assertEquals(1,env.selector.select(null).usable().size());
        assertEquals(env.selector.select(null).usable().getFirst().id(),
                resumes.getResumeDetail(id).resume().getPendingCandidate().getFollowUpQuestions().getFirst().savedFactId());
        assertEquals("负责培训新人",env.selector.select(null).usable().getFirst().content());
        assertEquals(Origin.QA_CONFIRMED,env.selector.select(null).usable().getFirst().factMeta().factOrigin());
    }

    @Test void conflictingAndUnverifiedEvidenceNeverEnterWritingPrompt() throws Exception {
        var conflict=env.memory.save(0,null,new EntryInput(Category.CAREER_FACT,"排班","管理 12 人",null,null,
                Scope.ALL_RELATED,master,"青禾零售","协助安排 8 名员工的班次"));
        var good=env.memory.save(1,null,new EntryInput(Category.CAREER_FACT,"排班","负责每周排班表",null,null,
                Scope.ALL_RELATED,master,"青禾零售","协助安排 8 名员工的班次"));
        var unknown=env.memory.save(2,null,new EntryInput(Category.CAREER_FACT,"经历","尚未核实的数据",null,null,
                Scope.ALL_RELATED,null,"",""));
        var calls=new AtomicInteger();
        engine.setLlmCaller((s,u,j,t)->{
            calls.incrementAndGet();
            if(s.contains("SUPPORTED")) return reply(new JSONObject().put(conflict.id(),"CONFLICT").put(good.id(),"SUPPORTED"));
            assertFalse(u.contains("管理 12 人"));
            assertFalse(u.contains("尚未核实的数据"));
            assertTrue(u.contains("负责每周排班表"));
            var id=point(u);
            return reply(new JSONObject().put("tailoredSummary","排班经验").put("tailoredMarkdown","擅自覆盖公司和学历")
                    .put("rewriteSuggestions",new JSONArray().put(new JSONObject().put("sourceId",id)
                    .put("suggestedRewrite","• - 协助 8 名员工排班，负责每周排班表").put("evidenceIds",List.of(id,good.id())))
                    .put(new JSONObject().put("sourceId","unknown").put("suggestedRewrite","不能出现"))));
        });
        var result=engine.tailorResume(master,TailorResumeRequest.builder().mode("GENERAL").build());
        assertEquals(2,calls.get());
        assertTrue(result.getConflictFactIds().containsAll(List.of(conflict.id(),unknown.id())));
        assertEquals(List.of(good.id()),result.getUsedFactIds());
        assertTrue(result.getTailoredMarkdown().contains("\n- 协助 8 名员工排班，负责每周排班表"));
        assertTrue(result.getTailoredMarkdown().contains("青禾零售 · 店长"));
        assertTrue(result.getTailoredMarkdown().contains("城市学院 · 本科"));
        assertTrue(result.getTailoredMarkdown().contains("负责每周排班表"));
        assertFalse(result.getTailoredMarkdown().contains("不能出现"));
        assertFalse(result.getTailoredMarkdown().contains("擅自覆盖"));
    }

    @ParameterizedTest
    @CsvSource({
        "运营,会员运营,巡店督导,青禾零售,店长,维护四个会员群,巡查六家门店的陈列",
        "应届,活动执行,编辑助理,校园实践,社团成员,参与迎新活动筹备,校对社团推送文案",
        "技术,测试工程师,实施顾问,云帆科技,交付工程师,维护接口回归用例,协助客户完成系统配置",
        "财务,应收会计,成本专员,南枝商贸,财务助理,核对客户回款,整理月度材料成本"
    })
    void twoRolesShareOneMasterAndNeverBorrowEvidence(String sector, String roleA, String roleB,
            String company,String realRole,String dutyA,String dutyB) throws Exception {
        String md = "# "+sector+"简历\n## 工作经历\n### "+company+" · "+realRole+"（2022.01 - 2024.12）\n- "
                +dutyA+"\n- "+dutyB+"\n## 教育背景\n城市学院 · 本科";
        long parent = resumes.createBlankResume(CreateBlankResumeRequest.builder().title(sector).structuredMarkdown(md).build()).resume().getId();
        engine.setLlmCaller((sys,user,json,timeout) -> {
            var line = user.lines().filter(s -> s.startsWith("可改写要点：")).findFirst().orElseThrow();
            var anchors = new JSONArray(line.substring(line.indexOf('[')));
            assertEquals(2,anchors.length());
            boolean first = user.contains(roleA);
            JSONArray edits = new JSONArray();
            for(int index : first ? new int[]{0,1} : new int[]{1,0}) {
                var a = anchors.getJSONObject(index);
                edits.put(new JSONObject().put("sourceId",a.getString("sourceId"))
                        .put("evidenceIds",List.of(a.getString("sourceId"))).put("suggestedRewrite",a.getString("original")));
            }
            return reply(new JSONObject().put("rewriteSuggestions",edits).put("tailoredMarkdown","未经许可的全文重排"));
        });
        var a=engine.tailorResume(parent,TailorResumeRequest.builder().customJobTitle(roleA)
                .customJdText("负责相关项目的协调执行、记录整理和团队日常沟通").build());
        var b=engine.tailorResume(parent,TailorResumeRequest.builder().customJobTitle(roleB)
                .customJdText("根据部门具体要求完成业务执行、问题汇总与同步").build());
        assertNotEquals(a.getSavedResumeId(),b.getSavedResumeId());
        for (var out : List.of(a,b)) {
            assertEquals("LOCKED",out.getGenerationMode());
            assertTrue(out.getTailoredMarkdown().contains(company+" · "+realRole+"（2022.01 - 2024.12）"));
            assertTrue(out.getTailoredMarkdown().contains("城市学院 · 本科"));
            assertTrue(out.getTailoredMarkdown().contains(dutyA) && out.getTailoredMarkdown().contains(dutyB));
            assertTrue(out.getFollowUpQuestions().isEmpty());
        }
        assertTrue(a.getTailoredMarkdown().indexOf(dutyA)<a.getTailoredMarkdown().indexOf(dutyB));
        assertTrue(b.getTailoredMarkdown().indexOf(dutyA)>b.getTailoredMarkdown().indexOf(dutyB));
        assertEquals(md,resumes.getResumeDetail(parent).draft().getStructuredMarkdown());
    }

    @Test void legacyImportNeverOverwritesOrRecreatesDismissedRecords() throws Exception {
        long track=env.tracks.ensureDefaultTrackExists().getId();
        var old = new com.zeqi.application.scoring.entity.JobEvaluationEntity();
        old.setPlatform("boss");
        old.setSourceRowId(20L);
        old.setTrackId(track);
        old.setResumeTailorJson(new JSONObject().put("sourceResumeId",master)
                .put("sourceResumeUpdatedAt",resumes.getResumeDetail(master).resume().getUpdatedAt().toString())
                .put("tailoredResumeMarkdown","# 历史优化稿").put("tailoredSummary","排班")
                .put("keywordAlignments", new JSONArray().put(new JSONObject().put("keyword","门店管理"))).toString());
        var evaluations=mock(com.zeqi.application.scoring.mapper.JobEvaluationMapper.class);
        when(evaluations.selectList(any())).thenReturn(List.of(old));
        ReflectionTestUtils.setField(engine,"evaluationMapper",evaluations);
        api.listResumes();
        assertEquals(0,resumes.countTailoredResumes(),"列表读取不得迁移数据");
        assertEquals(1,engine.syncMissingAdvisorTailors());
        var workspace=resumes.findTailorWorkspaceForJob("boss",20L,track);
        assertNotNull(workspace);
        assertNull(resumes.findTailoredResumeForJob("boss",20L,track));
        assertEquals(0,engine.syncMissingAdvisorTailors());
        assertEquals(workspace.getUpdatedAt(),version(workspace.getId()).expectedUpdatedAt());
        resumes.changeTailored(workspace.getId(),"discard",version(workspace.getId()));
        assertEquals(0,engine.syncMissingAdvisorTailors());
        assertEquals(0,resumes.countTailoredResumes());
    }

    @Test void fullDraftAndFollowUpSurviveConflictsAndConsecutiveAnswersUseFreshRevision() throws Exception {
        long plain = resumes.createBlankResume(CreateBlankResumeRequest.builder().title("运营")
                .structuredMarkdown("整理物料，负责现场引导。").build()).resume().getId();
        var conflict=env.memory.save(env.store.revision(),null,new EntryInput(Category.CAREER_FACT,"待核对","管理百人团队",
                null,null,Scope.ALL_RELATED,null,"",""));
        engine.setLlmCaller((s,u,j,t)->{
            if (s.contains("SUPPORTED")) return reply(new JSONObject().put(conflict.id(),"CONFLICT"));
            assertFalse(u.contains("管理百人团队"));
            if (u.contains("ANSWER：")) {
                String body="负责现场引导，根据签到表核对名单";
                if (u.contains("按签到人数分发物料")) body+="，按签到人数分发物料";
                if (u.contains("活动后清点剩余物资")) body+="，活动后清点剩余物资";
                return reply(new JSONObject().put("tailoredMarkdown",body));
            }
            return reply(new JSONObject().put("tailoredMarkdown","现场引导与物料整理").put("tailoredSummary","不会单独插入")
                    .put("targetPositioning","面向线下活动执行岗位").put("priorityOrder",List.of("现场引导"))
                    .put("trimSuggestions",List.of("精简开头"))
                    .put("followUpQuestions",List.of(new JSONObject().put("question","如何引导？"),
                            new JSONObject().put("question","物料如何处理？"),
                            new JSONObject().put("question","散场后做什么？"))));
        });
        var request = TailorResumeRequest.builder().mode("GENERAL").build();
        var first = engine.tailorResume(plain,request);
        assertEquals("FULL",first.getGenerationMode());
        assertEquals("现场引导与物料整理",first.getTailoredMarkdown());
        assertTrue(first.getChanges().isEmpty());
        assertTrue(first.getConflictFactIds().contains(conflict.id()));
        long id=first.getSavedResumeId();
        request.setWorkspaceId(id);
        var answers=List.of("根据签到表核对名单","按签到人数分发物料","活动后清点剩余物资");
        for (int i=0;i<answers.size();i++) {
            request.setQuestionId(first.getFollowUpQuestions().get(i).id());
            request.setExpectedUpdatedAt(version(id).expectedUpdatedAt());
            request.setAnswer(answers.get(i));
            var reply=engine.tailorResume(plain,request);
            assertTrue(reply.getTailoredMarkdown().contains(request.getAnswer()));
            assertEquals("面向线下活动执行岗位",reply.getTargetPositioning());
            assertEquals(first.getTrimSuggestions(),reply.getTrimSuggestions());
            assertEquals(first.getPriorityOrder(),reply.getPriorityOrder());
        }
        for (int i=0;i<answers.size();i++) {
            var detail=resumes.getResumeDetail(id).resume();
            var q=first.getFollowUpQuestions().get(i);
            var cmd=new VersionAction(detail.getUpdatedAt(),null,null,null,q.id(),"PERSONAL_ONLY",null,
                    detail.getPendingCandidate().getCareerRevision());
            if (i==2) {
                env.memory.save(env.store.revision(),null,new EntryInput(Category.CAREER_FACT,"另一个页面","已更新的个人资料",
                        null,null,Scope.PERSONAL_ONLY,null,"",""));
                assertEquals(409,api.versionAction(id,"fact",cmd).getStatusCode().value());
                var fresh=resumes.getResumeDetail(id).resume();
                cmd=new VersionAction(fresh.getUpdatedAt(),null,null,null,q.id(),"PERSONAL_ONLY",null,
                        fresh.getPendingCandidate().getCareerRevision());
            }
            assertEquals(200,api.versionAction(id,"fact",cmd).getStatusCode().value());
            var updated=resumes.getResumeDetail(id).resume().getPendingCandidate();
            assertEquals(env.store.revision(),updated.getCareerRevision());
            assertNotNull(updated.getFollowUpQuestions().get(i).savedFactId());
        }
    }

    @Test void derivedSourceUsesOriginalFactsAndRejectsChangedEvidence() throws Exception {
        var initial=engine.tailorResume(master,TailorResumeRequest.builder().mode("GENERAL").build());
        long id=initial.getSavedResumeId();
        resumes.changeTailored(id,"accept",version(id));
        long derived=resumes.changeTailored(id,"master",version(id)).resume().getId();
        var fact=env.memory.save(env.store.revision(),null,new EntryInput(Category.CAREER_FACT,"排班","每周整理排班表",null,null,
                Scope.ALL_RELATED,master,"","协助安排 8 名员工的班次"));
        engine.setLlmCaller((s,u,j,t)->{
            assertTrue(u.contains("每周整理排班表"));
            return reply(s.contains("SUPPORTED") ? new JSONObject().put(fact.id(),"SUPPORTED")
                    : new JSONObject().put("tailoredSummary","参与排班"));
        });
        var result=engine.tailorResume(derived,TailorResumeRequest.builder().mode("GENERAL").build());
        assertEquals(master,result.getEvidenceResumeId());
        assertEquals(derived,result.getSourceResumeId());
        var target=result.getSavedResumeId();
        var expected=version(target);
        resumes.updateResumeContent(master,UpdateResumeContentRequest.builder().structuredMarkdown(MD+"补充").build());
        assertTrue(resumes.getResumeDetail(target).resume().isTailorStale());
        assertEquals(409,api.versionAction(target,"accept",expected).getStatusCode().value());
        resumes.deleteResume(master);
        assertEquals(409,api.versionAction(target,"accept",expected).getStatusCode().value());
    }

    @Test void answerCannotBorrowSnippetAcrossExperienceHeadings() throws Exception {
        var source=resumes.getResumeDetail(master).resume();
        var report=ResumeTailorWorkbenchDto.builder().sourceResumeId(master).sourceResumeUpdatedAt(source.getUpdatedAt())
                .targetPlatform("custom").mode("GENERAL")
                .followUpQuestions(List.of(new FollowUpQuestion("q","带教情况？","","","青禾零售",
                        "核对优惠券的使用情况","带教门店新人",null))).build();
        var saved=resumes.saveJobSuggestion(master,SaveTailoredResumeRequest.builder().targetPlatform("custom")
                .tailorReport(report).tailoredMarkdown(MD).build()).resume();
        var entry=engine.confirmAnswer(saved.getId(),new VersionAction(saved.getUpdatedAt(),null,null,null,
                "q","ALL_RELATED",null,env.store.revision()));
        assertEquals("青禾零售",entry.factMeta().experienceAnchor());
        assertEquals("",entry.factMeta().originalSnippet());
    }

    @Test void normalizationVersionErrorsAndFrozenWritesStayRecoverable() throws Exception {
        var req=SaveTailoredResumeRequest.builder().targetPlatform(" BoSS ").targetJobId(20L)
                .title("运营/增长:一组").tailoredMarkdown("待确认的真实经历").build();
        long id=resumes.saveJobSuggestion(master,req).resume().getId();
        assertEquals("boss",resumes.findTailorWorkspaceForJob("",20L,null).getTargetPlatform());
        var before=version(id);
        assertEquals(400,api.activateResume(id).getStatusCode().value());
        assertEquals(400,api.renameResume(id,java.util.Map.of("expectedUpdatedAt"," ")).getStatusCode().value());
        assertEquals(400,api.batchDeleteResumes(java.util.Map.of("ids",List.of(id),"versions",java.util.Map.of(""+id,"bad"))).getStatusCode().value());
        assertEquals(409,api.batchDeleteResumes(java.util.Map.of("ids",List.of(id,99999L),
                "versions",java.util.Map.of(""+id,before.expectedUpdatedAt().toString()))).getStatusCode().value());
        var monitor=mock(com.zeqi.worker.scheduler.PlatformMonitorCoordinator.class);
        var provider=mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(monitor);
        ReflectionTestUtils.setField(resumes,"monitorProvider",provider);
        when(monitor.isMaintenanceFrozen()).thenReturn(true);
        assertEquals(409,api.versionAction(id,"accept",before).getStatusCode().value());
        assertEquals(before,version(id));
        when(monitor.isMaintenanceFrozen()).thenReturn(false);
        resumes.changeTailored(id,"accept",before);
        assertEquals("运营_增长_一组.md",resumes.findTailoredResumeForJob("BOSS",20L,null).getFileName());
        resumes.updateResumeContent(id,UpdateResumeContentRequest.builder().title("新名称").structuredMarkdown("改过的正文")
                .expectedUpdatedAt(version(id).expectedUpdatedAt()).build());
        resumes.changeTailored(id,"rollback",version(id));
        assertEquals("运营_增长_一组.md",resumes.findTailoredResumeForJob("boss",20L,null).getFileName());
        resumes.deleteResume(id);
        assertTrue(resumes.wasTailorDismissed("boss",20L,1L));
        assertFalse(resumes.wasTailorDismissed("boss",20L,2L));
    }

    @Test void unstructuredFallbackIsExplicitAndStaleMasterCannotBeAccepted() throws Exception {
        var original = resumes.createBlankResume(CreateBlankResumeRequest.builder().title("纯文本")
                .structuredMarkdown("应届毕业生，参与迎新活动并整理物料，负责现场引导。").build());
        engine.setLlmCaller((s,u,j,t)->reply(new JSONObject().put("tailoredMarkdown","应届毕业生，参与迎新活动并负责现场引导和物料整理。")));
        var result=engine.tailorResume(original.resume().getId(),TailorResumeRequest.builder().mode("GENERAL").build());
        assertEquals("FULL",result.getGenerationMode());
        assertFalse(result.getWarnings().isEmpty());
        var id=result.getSavedResumeId();
        var previous=version(id);
        resumes.updateResumeContent(original.resume().getId(),UpdateResumeContentRequest.builder()
                .structuredMarkdown("已修正的经历").build());
        assertEquals(409,api.versionAction(id,"accept",previous).getStatusCode().value());
        assertEquals(previous,version(id));
        assertFalse(resumes.getResumeDetail(id).resume().isHasAccepted());
    }

    @Test void readOnlyGetNoImplicitWriteAndHttpRequiresObservedVersion() throws Exception {
        var result=engine.tailorResume(master,TailorResumeRequest.builder().mode("GENERAL").build());
        long id=result.getSavedResumeId();
        var version=version(id);
        var http=MockMvcBuilders.standaloneSetup(api).build();
        String path="/api/resumes/"+id+"/versions/accept";
        http.perform(get("/api/resumes")).andExpect(status().isOk());
        http.perform(get("/api/resumes/"+id)).andExpect(status().isOk());
        assertEquals(version,version(id));
        http.perform(post(path).contentType("application/json").content("{}")).andExpect(status().isForbidden());
        http.perform(post(path).header("X-ZeQi-Request","1").contentType("application/json").content("{}"))
                .andExpect(status().isConflict());
        String body=new JSONObject().put("expectedUpdatedAt",version.expectedUpdatedAt().toString()).toString();
        http.perform(post(path).header("X-ZeQi-Request","1").contentType("application/json").content(body)).andExpect(status().isOk());
        http.perform(post(path).header("X-ZeQi-Request","1").contentType("application/json").content(body)).andExpect(status().isConflict());
    }
}
