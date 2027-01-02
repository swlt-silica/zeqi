package com.zeqi.application.career;

import com.zeqi.application.scoring.service.ScoringSchemaInitializer;
import com.zeqi.application.scoring.service.ResumeResolutionService;
import com.zeqi.application.scoring.dto.ResumeModels.CreateBlankResumeRequest;
import com.zeqi.application.scoring.mapper.UserResumeMapper;
import org.springframework.test.util.ReflectionTestUtils;
import com.zeqi.worker.scheduler.PlatformMonitorCoordinator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.util.List;
import static com.zeqi.application.career.CareerModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CareerFeedbackTest {
    @TempDir Path temp;
    final CareerMemoryTest env=new CareerMemoryTest();
    CareerFeedbackService feedback;
    CareerStore store;

    @BeforeEach void init() {
        env.temp=temp;
        env.setUp();
        store=env.store;
        feedback=new CareerFeedbackService(store);
    }

    private CareerTransferService transfer() {
        return new CareerTransferService(store,env.dossiers,env.memory,env.selector,env.snapshots);
    }

    private Profile profile(String stage) {
        return new Profile(stage,new Skills("门店培训",""),List.of(),List.of(),new Roadmap("",""));
    }

    @Test void contextHonorsScopeStatusExpiryAndSecretsWithoutAnAgent() {
        long track=env.tracks.ensureDefaultTrackExists().getId();
        env.dossiers.save(store.revision(),profile("零售门店管理经验"));
        var context=new AgentCoreContextProvider(store,env.dossiers,env.selector);
        add("已确认的门店排班工作",Scope.ALL_RELATED,null);
        add("仅本方向的陈列培训",Scope.TRACK_ONLY,track);
        add("私人项目记录",Scope.PERSONAL_ONLY,null);
        var proposed=add("尚未确认的内容",Scope.ALL_RELATED,null);
        var rejected=add("用户拒绝的内容",Scope.ALL_RELATED,null);
        var old=add("已经被替换",Scope.ALL_RELATED,null);
        store.db.update("UPDATE agent_memory_item SET status='PROPOSED' WHERE id=?",proposed.id());
        store.db.update("UPDATE agent_memory_item SET status='SUPERSEDED' WHERE id=?",old.id());
        env.memory.reject(store.revision(),rejected.id());
        add("联系电话 13800138000，邮箱 sample@example.org",Scope.ALL_RELATED,null);
        add("Cookie: sample=do_not_expose",Scope.ALL_RELATED,null);
        var note=env.memory.save(store.revision(),null,new EntryInput(Category.PREFERENCE_EXPLICIT,"我的偏好",
                "倾向白班，电话 13800138000","EPHEMERAL",null,null,null,null,null));
        // 即使在设置中显式关闭智能体总开关，职业档案与补充经历上下文依然独立可用
        store.db.update("UPDATE agent_user_state SET agent_enabled=0 WHERE id=1");
        assertEquals(0,store.db.queryForObject("SELECT agent_enabled FROM agent_user_state",Integer.class));
        String match=context.core(track,null,"零售门店排班陈列培训").text();
        assertTrue(match.contains("门店排班") && match.contains("陈列培训") && match.contains("倾向白班"),match);
        assertTrue(match.codePointCount(0,match.length())<=350);
        assertFalse(context.core(track+1,null,"培训").text().contains("陈列培训"));
        assertFalse(context.greeting(track,null,"门店").text().contains("倾向白班"));
        String interview=context.interview(track,null,"门店").text();
        assertTrue(interview.contains("陈列培训"));
        assertFalse(interview.contains("缺少的数字只提问"),"用户资料块只包含经历");
        for (String excluded:List.of("私人项目","尚未确认","用户拒绝","已经被替换","13800138000","sample@example","do_not_expose"))
            assertFalse((match+interview).contains(excluded),excluded);
        store.db.update("UPDATE agent_memory_item SET expires_at='2001-01-01' WHERE id=?",note.id());
        assertFalse(context.core(track,null,"白班").text().contains("倾向白班"));
        assertTrue(feedback.search("倾向白班").isEmpty());
        assertEquals(1,env.controller.workspace().health().expired());
        env.memory.review(store.revision(),note.id());
        assertTrue(context.core(track,null,"白班").text().contains("倾向白班"));
    }

    @Test void normalLatencyAndEmploymentPhrasesSurviveContextSnapshotAndTransfer() {
        String line="接口 P99 RT: 120ms 优化至 35ms，RT=35ms";
        String english="Worked at: Alibaba";
        String techOps="优化 Token: 刷新机制与 Cookie: 跨域登录，排查 /var/log/nginx 日志，大促口令：红包裂变";
        for (String text:List.of(line,english,techOps)) {
            assertEquals(text,CareerPrivacy.field(text));
            assertTrue(CareerPrivacy.resume(text,null).contains(text));
            add(text,Scope.ALL_RELATED,null);
        }
        for (var secret:List.of("at=demo_token_999","rt=12345678","userid=12345","cusername=private-name",
                "Cookie: at=120ms","Bearer test-token-1234","api_key: example-key","token: sk-leak99999","/home/demo/file")) {
            assertTrue(CareerPrivacy.field(secret).isBlank(),secret);
        }
        var files=transfer();
        var saved=env.snapshots.create(store.revision());
        var data=files.export(store.revision(),"md");
        assertEquals(3,files.apply(store.revision(),CareerTransferService.Mode.REPLACE,"md",data).imported());
        env.snapshots.restore(store.revision(),saved);
        assertEquals(3,env.selector.select(null).usable().size());
    }

    @Test void lockedDuplicateKeepsDifferentRoleOnBothImports() {
        String line="负责门店员工培训和排班";
        var locked=env.memory.save(0,null,new EntryInput(Category.CAREER_FACT,"在职经历",line,
                null,null,Scope.ALL_RELATED,null,"店长",""));
        env.memory.toggleLock(1,locked.id());
        var item=new CareerTransferService.Item(Category.CAREER_FACT,"晋升经历",line,"PERMANENT",
                Scope.ALL_RELATED,null,"主管",null,null);
        var data=store.encode(new CareerTransferService.Archive(1,null,List.of(item,item)))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (var mode:List.of(CareerTransferService.Mode.MERGE,CareerTransferService.Mode.REPLACE)) {
            var result=transfer().apply(store.revision(),mode,"json",data);
            assertEquals(1,result.imported());
            assertEquals(1,result.skipped());
            assertTrue(env.selector.requireEntry(locked.id()).locked());
            assertEquals(2,env.selector.entries().size());
            assertTrue(env.selector.entries().stream().anyMatch(e->"主管".equals(e.factMeta().experienceAnchor())));
        }
    }

    @Test void emptyRecoveryFenceIsBadRequestWithoutAnyWrite() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(env.controller).build();
        mvc.perform(post("/api/career/transfer/import?mode=REPLACE&format=md&revision=0")
                .header("X-ZeQi-Request","1").content("# 职业档案\n## 恢复数据\n\n~~~json\n~~~"))
                .andExpect(status().isBadRequest());
        assertEquals(0,store.revision());
        assertTrue(env.snapshots.list().isEmpty());
    }

    @Test void greetingFollowsOriginalMasterThroughDerivedAndTailoredVersions() throws Exception {
        var a=env.resumes.createBlankResume(CreateBlankResumeRequest.builder().title("门店母版")
                .structuredMarkdown("青禾门店的排班记录").build()).resume();
        var b=env.resumes.createBlankResume(CreateBlankResumeRequest.builder().title("技术母版")
                .structuredMarkdown("乙方技术组的开发记录").build()).resume();
        var derived=env.resumes.duplicateResume(a.getId(),"通用优化母版").resume();
        var tailored=env.resumes.duplicateResume(a.getId(),"运营岗位定稿").resume();
        store.db.update("UPDATE user_resume SET generated_origin='AI_OPTIMIZED',parent_resume_id=? WHERE id=?",a.getId(),derived.getId());
        store.db.update("UPDATE user_resume SET resume_kind='TAILORED',has_accepted=1,parent_resume_id=? WHERE id=?",derived.getId(),tailored.getId());
        env.memory.save(store.revision(),null,new EntryInput(Category.CAREER_FACT,"门店","负责青禾门店带教",
                null,null,Scope.ALL_RELATED,a.getId(),"青禾门店",""));
        env.memory.save(store.revision(),null,new EntryInput(Category.CAREER_FACT,"开发","独立负责技术平台研发",
                null,null,Scope.ALL_RELATED,b.getId(),"乙方技术组",""));
        add("参与每周交流分享",Scope.ALL_RELATED,null);
        var mapper=(UserResumeMapper)ReflectionTestUtils.getField(env.resumes,"userResumeMapper");
        var service=new ResumeResolutionService(mapper,env.resumes,env.prefs);
        ReflectionTestUtils.setField(service,"careerContext",new AgentCoreContextProvider(store,env.dossiers,env.selector));
        for (var row:List.of(a,derived,tailored)) {
            var snapshot=service.resolve(ResumeResolutionService.ResumeContext.ofExplicit(row.getId(),"boss"));
            assertEquals(a.getId(),snapshot.evidenceResumeId());
            var text=service.greetingContext(snapshot,"技术平台研发").text();
            assertTrue(text.contains("青禾门店带教") && text.contains("每周交流分享"),text);
            assertFalse(text.contains("技术平台研发"),text);
        }
        var fromB=service.resolve(ResumeResolutionService.ResumeContext.ofExplicit(b.getId(),"boss"));
        assertFalse(service.greetingContext(fromB,"青禾门店带教").text().contains("青禾门店"));
        store.db.update("DELETE FROM user_resume WHERE id=?",a.getId());
        var missing=service.resolve(ResumeResolutionService.ResumeContext.ofExplicit(tailored.getId(),"boss"));
        assertNull(missing.evidenceResumeId());
        String text=service.greetingContext(missing,"技术平台研发").text();
        assertTrue(text.contains("每周交流分享") && !text.contains("技术平台研发"),text);
    }

    @Test void greetingPreviewUsesSanitizedFactsAndExcludesPersonalNotes() {
        long track=env.tracks.ensureDefaultTrackExists().getId();
        add("参与新员工培训，每月安排班次",Scope.TRACK_ONLY,track);
        add("私人的求职打算",Scope.PERSONAL_ONLY,null);
        var context=new AgentCoreContextProvider(store,env.dossiers,env.selector);
        var resolution=spy(new com.zeqi.application.scoring.service.ResumeResolutionService(null,env.resumes,env.prefs));
        org.springframework.test.util.ReflectionTestUtils.setField(resolution,"careerContext",context);
        var snapshot=new com.zeqi.application.scoring.service.ResumeResolutionService.ResolvedResumeSnapshot(
                1L,"定稿",com.zeqi.application.scoring.service.ResumeResolutionService.SOURCE_JOB_TAILORED,
                "机器生成的成果","上次生成的未确认能力","有门店经验",track,null,null,List.of());
        doReturn(snapshot).when(resolution).resolve(any());
        var preview=new com.zeqi.application.controller.AiConfigController();
        org.springframework.test.util.ReflectionTestUtils.setField(preview,"resumeResolutionService",resolution);
        org.springframework.test.util.ReflectionTestUtils.setField(preview,"aiService",mock(com.zeqi.application.service.AiService.class));
        var result=preview.previewGreeting(java.util.Map.of("sampleJobName","门店培训","invokeLlm",false));
        assertEquals(200,result.getStatusCode().value());
        String prompt=(String) result.getBody().get("renderedPrompt");
        assertTrue(prompt.contains("参与新员工培训"));
        assertFalse(prompt.contains("私人的求职打算"));
        assertFalse(prompt.contains("上次生成的未确认能力") || prompt.contains("机器生成的成果"));
        assertTrue(result.getBody().get("careerSource").toString().contains("经历"));
    }

    @Test void staleDerivedDocumentsAndUnconfirmedFactsCannotBecomeEvidence() throws Exception {
        var original=env.resumes.createBlankResume(com.zeqi.application.scoring.dto.ResumeModels.CreateBlankResumeRequest
                .builder().title("原版").structuredMarkdown("这是本人写下的门店排班经历").build()).resume();
        var copy=env.resumes.duplicateResume(original.getId(),"衍生母版").resume();
        store.db.update("UPDATE user_resume SET generated_origin='AI_OPTIMIZED', parent_resume_id=?, structured_markdown=? WHERE id=?",
                original.getId(),"模型写入的未确认招聘经验",copy.getId());
        assertThrows(IllegalArgumentException.class,()->env.memory.save(store.revision(),null,
                new EntryInput(Category.CAREER_FACT,"不可信","人工智能生成的新数字",null,null,Scope.ALL_RELATED,
                        copy.getId(),"","未确认招聘经验")));
        assertTrue(env.resumes.contextResumeText(copy.getId()).contains("门店排班"));
        assertFalse(env.resumes.contextResumeText(copy.getId()).contains("未确认招聘经验"));
        store.db.update("DELETE FROM user_resume WHERE id=?",original.getId());
        assertTrue(env.resumes.contextResumeText(copy.getId()).isEmpty());
    }

    @Test void importedFactsRequireConfirmationAndNeverAcquireAnotherTracksScope() {
        long track=env.tracks.ensureDefaultTrackExists().getId();
        env.dossiers.save(store.revision(),profile("旧职业定位"));
        add("为新员工安排实操培训",Scope.TRACK_ONLY,track);
        var files=transfer();
        for(String format:List.of("md","json")) {
            byte[] bytes=files.export(store.revision(),format);
            var saved=files.apply(store.revision(),CareerTransferService.Mode.REPLACE,format,bytes);
            assertEquals(1,saved.imported());
            assertTrue(env.selector.select(track).usable().isEmpty());
            assertEquals("AUTO_PRE_IMPORT",env.snapshots.list().getFirst().triggerType());
            env.memory.confirm(store.revision(),env.selector.entries().getFirst().id());
            assertEquals(1,env.selector.select(track).usable().size());
            assertTrue(env.selector.select(null).usable().isEmpty());
            env.snapshots.restore(store.revision(),saved.snapshotId());
            assertEquals(1,env.selector.select(track).usable().size());
        }
        var item=new CareerTransferService.Item(Category.CAREER_FACT,"外部记录","原方向已经不存在",null,
                Scope.TRACK_ONLY,"设备上不存在的方向","",null,null);
        var data=store.encode(new CareerTransferService.Archive(1,null,List.of(item))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var result=files.apply(store.revision(),CareerTransferService.Mode.MERGE,"json",data);
        assertEquals(1,result.personalOnly());
        assertEquals(Scope.PERSONAL_ONLY,env.selector.entries().stream().filter(e->"PROPOSED".equals(e.status()))
                .findFirst().orElseThrow().factMeta().reuseScope());
    }

    @Test void importsProtectLocksRejectedFingerprintsAndRollbackOnBadRows() {
        var files=transfer();
        env.dossiers.save(0,profile("文件里的定位"));
        var dropped=add("用户不再希望使用这条内容",Scope.ALL_RELATED,null);
        add("希望导入的新内容",Scope.ALL_RELATED,null);
        var bytes=files.export(store.revision(),"json");
        env.memory.reject(store.revision(),dropped.id());
        env.dossiers.save(store.revision(),profile("本机锁定的定位"));
        env.dossiers.toggleLock(store.revision(),"stageSummary");
        var locked=add("本机受保护的内容",Scope.PERSONAL_ONLY,null);
        env.memory.toggleLock(store.revision(),locked.id());
        var old=add("后加的记录",Scope.ALL_RELATED,null);
        for (var mode:CareerTransferService.Mode.values()) {
            var result=files.apply(store.revision(),mode,"json",bytes);
            assertEquals("本机锁定的定位",env.dossiers.current().profile().stageSummary());
            assertTrue(env.selector.requireEntry(locked.id()).locked());
            assertFalse(env.selector.entries().stream().anyMatch(x->x.content().equals(dropped.content())));
            assertEquals(mode==CareerTransferService.Mode.MERGE,env.selector.entries().stream().anyMatch(x->x.id().equals(old.id())));
            env.snapshots.restore(store.revision(),result.snapshotId());
            assertEquals(old.content(),env.selector.requireEntry(old.id()).content());
        }
        long revision=store.revision();
        var before=env.snapshots.list();
        var invalid=new CareerTransferService.Item(Category.CAREER_FACT,"","非法记录",null,Scope.ALL_RELATED,null,null,null,null);
        var broken=store.encode(new CareerTransferService.Archive(1,null,List.of(invalid))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class,()->files.apply(revision,CareerTransferService.Mode.REPLACE,"json",broken));
        assertEquals(revision,store.revision());
        assertEquals(before,env.snapshots.list());
        assertEquals(old.content(),env.selector.requireEntry(old.id()).content());
    }

    @Test void transferGuardsSizeCredentialsCsrfAndConcurrentUpdates() throws Exception {
        var files=transfer();
        add("线下培训和现场带教",Scope.ALL_RELATED,null);
        long rev=store.revision();
        var bytes=files.export(rev,"json");
        var mvc=MockMvcBuilders.standaloneSetup(env.controller).build();
        String path="/api/career/transfer/import?mode=MERGE&format=json&revision="+rev;
        mvc.perform(post(path).content(bytes)).andExpect(status().isForbidden());
        mvc.perform(post(path).header("X-ZeQi-Request","1").content(bytes)
                .with(r->{r.setRemoteAddr("192.0.2.2");return r;})).andExpect(status().isForbidden());
        mvc.perform(post(path).header("X-ZeQi-Request","1").content(new byte[1024*1024+1])).andExpect(status().isBadRequest());
        mvc.perform(post(path).header("X-ZeQi-Request","1").content(bytes)).andExpect(status().isOk());
        mvc.perform(post(path).header("X-ZeQi-Request","1").content(bytes)).andExpect(status().isConflict());
        assertThrows(Conflict.class,()->files.export(rev,"md"));
        var big=java.util.Collections.nCopies(501,new CareerTransferService.Item(Category.CAREER_FACT,"测试","门店经历",
                null,Scope.ALL_RELATED,null,null,null,null));
        var over=store.encode(new CareerTransferService.Archive(1,null,big)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class,()->files.apply(store.revision(),CareerTransferService.Mode.MERGE,"json",over));
        assertFalse(CareerPrivacy.field("参加 https://example.org 的内容维护").isEmpty());
        for (String value:List.of("Cookie: demo=hidden","api_key: abcdefgh","D:\\sample\\note.md","/home/example/test")) {
            assertTrue(CareerPrivacy.field(value).isEmpty());
            assertTrue(CareerPrivacy.resume(value,null).isEmpty());
        }
        add("Cookie: demo=must_not_escape",Scope.PERSONAL_ONLY,null);
        assertThrows(IllegalArgumentException.class,()->files.export(store.revision(),"json"));
        assertThrows(IllegalArgumentException.class,()->files.export(store.revision(),"md"));
        assertThrows(IllegalArgumentException.class,()->env.snapshots.create(store.revision()));
    }

    private Entry add(String text,Scope scope, Long track) {
        return env.memory.save(store.revision(),null,new EntryInput(Category.CAREER_FACT,"已确认经历",text,
                null,track,scope,null,"",""));
    }

    @Test void indexFollowsEditsExpirationRemovalAndRepair() {
        var first=add("在门店负责年度盘点与商品调拨",Scope.ALL_RELATED,null);
        new ScoringSchemaInitializer(env.ds).ensureSchema();
        assertEquals(List.of(first.id()),feedback.search("年度盘点"));
        assertEquals(List.of(first.id()),feedback.search("调拨"));
        assertEquals(List.of(),feedback.search("\" OR *"));
        env.memory.save(store.revision(),first.id(),new EntryInput(Category.CAREER_FACT,"新经历","组织新品陈列培训",
                null,null,Scope.ALL_RELATED,null,"",""));
        assertTrue(feedback.search("年度盘点").isEmpty());
        store.db.update("DELETE FROM agent_memory_fts");
        new ScoringSchemaInitializer(env.ds).ensureSchema();
        assertTrue(feedback.search("新品陈列").isEmpty(),"重启不全量重建");
        long rev=store.revision();
        feedback.rebuildFtsIndex();
        assertEquals(rev,store.revision());
        assertEquals(List.of(first.id()),feedback.search("新品陈列"));
        store.db.update("UPDATE agent_memory_item SET valid_to='2000-01-01' WHERE id=?",first.id());
        assertTrue(feedback.search("新品陈列").isEmpty());
        store.db.update("UPDATE agent_memory_item SET valid_to=NULL WHERE id=?",first.id());
        env.memory.reject(store.revision(),first.id());
        assertEquals(0,store.db.queryForObject("SELECT count(*) FROM agent_memory_fts",Integer.class));
    }

    @Test void feedbackTitlesIncludeTailoredAndOptimizedResumesWithoutMakingThemFactSources() throws Exception {
        var master=env.resumes.createBlankResume(CreateBlankResumeRequest.builder().title("原始经历").build()).resume();
        var tailored=env.resumes.duplicateResume(master.getId(),"运营专岗定稿").resume();
        var derived=env.resumes.duplicateResume(master.getId(),"优化的母版").resume();
        store.db.update("UPDATE user_resume SET resume_kind='TAILORED',has_accepted=1 WHERE id=?",tailored.getId());
        store.db.update("UPDATE user_resume SET generated_origin='AI_OPTIMIZED' WHERE id=?",derived.getId());
        for (var row:List.of(tailored,derived)) {
            feedback.delivery("boss",row.getId(),null,row.getId()+"@2026-06-12T10:33:00");
            var view=env.controller.workspace();
            assertEquals(row.getTitle(),view.health().conversions().getFirst().title());
            assertFalse(view.masters().stream().anyMatch(x->x.id()==row.getId()));
        }
    }

    @Test void stageChangesKeepActualRevisionWithoutInflatingConversions() {
        String tag="5@2026-06-12T10:33:00";
        feedback.delivery("boss",7L,3L,tag);
        feedback.delivery("boss",7L,3L,tag);
        store.db.update("INSERT INTO job_application_tracker(platform,job_key,source_row_id,stage,track_id) VALUES('boss','k',7,'APPLIED',3)");
        store.db.update("UPDATE job_application_tracker SET stage='REPLIED'");
        store.db.update("UPDATE job_application_tracker SET stage='REPLIED'");
        store.db.update("UPDATE job_application_tracker SET stage='INTERVIEWING'");
        store.db.update("UPDATE job_application_tracker SET stage='OFFER'");
        assertEquals(4,store.db.queryForObject("SELECT count(*) FROM agent_event_log WHERE event_type='STAGE'",Integer.class));
        assertEquals(List.of(new CareerFeedbackService.Conversion(tag,null,1,1,1,1)),feedback.health(List.of()).conversions());
        assertEquals(0,store.revision());
    }

    @Test void freezeBlocksFootprintsAndRebuildWithoutChangingRevision() {
        var beans=new DefaultListableBeanFactory();
        var monitor=mock(PlatformMonitorCoordinator.class);
        when(monitor.isMaintenanceFrozen()).thenReturn(true);
        beans.registerSingleton("maintenance",monitor);
        var guarded=new CareerStore(env.ds,store.json,new DataSourceTransactionManager(env.ds),
                beans.getBeanProvider(PlatformMonitorCoordinator.class));
        var service=new CareerFeedbackService(guarded);
        service.delivery("boss",31L,null,"13@t");
        assertEquals(0,store.db.queryForObject("SELECT count(*) FROM agent_event_log",Integer.class));
        assertThrows(Conflict.class,service::rebuildFtsIndex);
        assertEquals(0,store.revision());
    }
}
