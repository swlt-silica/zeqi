package com.zeqi.application.career;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import static com.zeqi.application.career.CareerStore.*;

// 仅保存行为类型、归属与版本。聊天、联系方式、简历原文和模型回复均不进入事件表。
@Service
@Slf4j
public class CareerFeedbackService {
    private final CareerStore store;
    public CareerFeedbackService(CareerStore store) { this.store=store; }

    public void checkMaintenance() { store.checkMaintenance(); }

    public enum Event { DEEP_ANALYSIS, INTERVIEW_PREP, REJECTION_REVIEW, NEGOTIATION, DIRECTION_EXPLORE, DELIVERY }

    public void activity(Event event,String platform, Long jobId, Long trackId) {
        record(event,platform,jobId,trackId,null);
    }

    public void delivery(String platform, long jobId, Long trackId, String revisionTag) {
        record(Event.DELIVERY,platform,jobId,trackId,revisionTag);
    }

    private void record(Event event,String platform,Long jobId,Long trackId,String revisionTag) {
        try {
            store.guarded(() -> store.db.update("""
                    INSERT INTO agent_event_log(event_type,platform,job_id,track_id,resume_revision_tag,occurred_at)
                    VALUES (?,?,?,?,?,?)
                    """,event.name(),platform,jobId,trackId,revisionTag,now()));
        } catch (RuntimeException ex) {
            // 投递已有回执，记录失败不能诱导用户重发。
            log.warn("未记录本次求职足迹（{}）",ex.getClass().getSimpleName());
        }
    }

    public void rebuildFtsIndex() { rebuildFtsIndex(null); }

    void rebuildFtsIndex(Long expectedRevision) {
        store.guarded(() -> {
            if (expectedRevision!=null && store.revision()!=expectedRevision) throw new CareerModels.Conflict("资料已更新，请刷新后重试");
            store.db.update("DELETE FROM agent_memory_fts");
            return store.db.update("""
                    INSERT INTO agent_memory_fts(item_id,title,content)
                    SELECT id,title,content FROM agent_memory_item WHERE status='ACTIVE'
                    """);
        });
    }

    /** 绑定字面短语，用户输入不能变成检索语法。短于三个字时直接查原表。 */
    public List<String> search(String input) {
        String q=required(input,80);
        String time=now();
        boolean shortTerm=q.codePointCount(0,q.length())<3;
        String where=shortTerm ? "instr(lower(m.title||' '||m.content),lower(?))>0"
                : "m.id IN (SELECT item_id FROM agent_memory_fts WHERE agent_memory_fts MATCH ?)";
        return store.db.queryForList("""
                SELECT m.id FROM agent_memory_item m WHERE m.status='ACTIVE' AND m.valid_from<=?
                AND (m.valid_to IS NULL OR m.valid_to>?) AND (m.expires_at IS NULL OR m.expires_at>?) AND
                """+where+" ORDER BY m.pinned_core DESC,m.updated_at DESC,m.id LIMIT 100",
                String.class,time,time,time,shortTerm ? q : "\""+q.replace("\"","\"\"")+"\"");
    }

    public record Conversion(String revision, String title, int contacted, int replies, int interviews, int offers) {}
    public record Health(int pending,int expired,int review,int recheck,int duplicates,List<Conversion> conversions) {}

    Health health(List<CareerModels.Entry> entries) {
        String time=now();
        int pending=0,expired=0,review=0,recheck=0;
        for (var e: entries) {
            if ("PROPOSED".equals(e.status())) pending++;
            if (e.expiresAt()!=null && e.expiresAt().compareTo(time)<=0) expired++;
            else if (e.reviewAfterAt()!=null && e.reviewAfterAt().compareTo(time)<=0) review++;
            if (e.needsRecheck()) recheck++;
        }
        int duplicates=store.db.queryForObject("""
                SELECT count(*) FROM (SELECT content_fingerprint FROM agent_memory_item
                WHERE status='ACTIVE' GROUP BY content_fingerprint HAVING count(*)>1)
                """,Integer.class);
        // 同一版同一岗位重复沟通只计一次；未记录真实版本的历史岗位不推测归属。
        var conversions=store.db.query("""
                WITH per_job AS (
                  SELECT resume_revision_tag tag,platform,job_id,max(id) last_id,
                    max(event_type='DELIVERY') sent, max(stage='REPLIED') replied,
                    max(stage IN ('INTERVIEW_SCHEDULED','INTERVIEWING')) interviewed,max(stage='OFFER') offered
                  FROM agent_event_log WHERE resume_revision_tag IS NOT NULL
                  GROUP BY resume_revision_tag,platform,job_id
                )
                SELECT tag,r.title,count(*),sum(replied),sum(interviewed),sum(offered)
                FROM per_job LEFT JOIN user_resume r ON r.id=CAST(substr(tag,1,instr(tag,'@')-1) AS INTEGER)
                WHERE sent=1 GROUP BY tag,r.title ORDER BY max(last_id) DESC LIMIT 10
                """,(r,i)->new Conversion(r.getString(1),r.getString(2),r.getInt(3),r.getInt(4),r.getInt(5),r.getInt(6)));
        return new Health(pending,expired,review,recheck,duplicates,conversions);
    }
}
