package com.zeqi.application.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.service.ScoringWriteLock;
import com.zeqi.worker.scheduler.PlatformMonitorCoordinator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;

import static com.zeqi.application.agent.AgentModels.*;

/** M4 参谋会话、消息与提案 SQLite 存储（共享 ScoringWriteLock 与维护冻结防线）。 */
@Component
public class AgentStore {
    final JdbcTemplate db;
    final ObjectMapper json;
    private final PlatformTransactionManager tx;
    private final ObjectProvider<PlatformMonitorCoordinator> maintenance;

    public AgentStore(DataSource ds, ObjectMapper json, PlatformTransactionManager tx,
                      ObjectProvider<PlatformMonitorCoordinator> maintenance) {
        this.db = new JdbcTemplate(ds);
        this.json = json;
        this.tx = tx;
        this.maintenance = maintenance;
    }

    <T> T read(Supplier<T> action) {
        return new TransactionTemplate(tx).execute(s -> action.get());
    }

    <T> T write(Supplier<T> action) {
        return ScoringWriteLock.executeInWriteTransaction(tx, () -> {
            var coordinator = maintenance != null ? maintenance.getIfAvailable() : null;
            if (coordinator != null && coordinator.isMaintenanceFrozen()) {
                throw new ConflictException("正在维护数据，请稍后重试");
            }
            db.update("UPDATE agent_user_state SET id=id WHERE 1=0");
        }, action);
    }

    static String now() {
        return LocalDateTime.now().toString();
    }

    String encode(Object obj) {
        try { return json.writeValueAsString(obj); }
        catch (JsonProcessingException e) { throw new IllegalStateException("序列化参谋数据失败", e); }
    }

    <T> T decode(String text, TypeReference<T> ref, T fallback) {
        if (text == null || text.isBlank()) return fallback;
        try { return json.readValue(text, ref); }
        catch (Exception ignored) { return fallback; }
    }

    public boolean isAgentEnabled() {
        return read(() -> {
            List<Integer> rows = db.query("SELECT agent_enabled FROM agent_user_state WHERE id=1",
                    (r, i) -> r.getInt(1));
            return !rows.isEmpty() && rows.getFirst() == 1;
        });
    }

    public void updateAgentEnabled(boolean enabled) {
        write(() -> db.update("UPDATE agent_user_state SET agent_enabled=?,updated_at=? WHERE id=1",
                enabled ? 1 : 0, now()));
    }

    public long dailyTokenBudget() {
        return read(() -> {
            List<Long> rows = db.query("SELECT daily_token_budget FROM agent_user_state WHERE id=1",
                    (r, i) -> r.getLong(1));
            return rows.isEmpty() ? 200_000L : Math.max(0L, rows.getFirst());
        });
    }

    public void updateDailyTokenBudget(long budget) {
        long clamped = Math.max(0L, Math.min(50_000_000L, budget));
        write(() -> db.update("UPDATE agent_user_state SET daily_token_budget=?,updated_at=? WHERE id=1", clamped, now()));
    }

    public SessionSummary ensureSession(String sessionId, String titleHint) {
        return ensureSession(sessionId, titleHint, Map.of());
    }

    public SessionSummary ensureSession(String sessionId, String titleHint, Map<String, Object> context) {
        return write(() -> {
            Map<String, Object> safeCtx = context != null ? context : Map.of();
            if (sessionId != null && !sessionId.isBlank()) {
                var existing = findSession(sessionId);
                if (existing != null) {
                    if ((existing.context() == null || existing.context().isEmpty()) && !safeCtx.isEmpty()) {
                        db.update("UPDATE agent_chat_session SET context_json=?,updated_at=? WHERE id=?",
                                encode(safeCtx), now(), existing.id());
                        return new SessionSummary(existing.id(), existing.title(), existing.messageCount(),
                                existing.createdAt(), existing.updatedAt(), safeCtx);
                    }
                    return existing;
                }
            }
            String id = (sessionId != null && !sessionId.isBlank()) ? sessionId.trim() : UUID.randomUUID().toString();
            String title = AgentEgressSanitizer.clip(
                    titleHint == null || titleHint.isBlank() ? "新的求职咨询" : titleHint.strip().replaceAll("\\s+", " "), 32);
            String at = now();
            db.update("""
                    INSERT INTO agent_chat_session(id,title,context_json,message_count,created_at,updated_at)
                    VALUES (?,?,?,0,?,?)
                    """, id, title, encode(safeCtx), at, at);
            return new SessionSummary(id, title, 0, at, at, safeCtx);
        });
    }

    public SessionSummary findSession(String id) {
        var rows = db.query("SELECT id,title,message_count,created_at,updated_at,context_json FROM agent_chat_session WHERE id=?",
                (r, i) -> new SessionSummary(
                        r.getString(1), r.getString(2), r.getInt(3), r.getString(4), r.getString(5),
                        decode(r.getString(6), new TypeReference<>() {}, Map.of())
                ), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按业务归属键（如 job:boss:101 / resume:3 / company:xxx）找回最近一次同对象对话，避免切岗串上下文。 */
    public SessionSummary findLatestSessionByScopeKey(String scopeKey) {
        if (scopeKey == null || scopeKey.isBlank()) return null;
        String target = scopeKey.trim();
        return read(() -> {
            List<SessionSummary> recent = db.query("""
                    SELECT id,title,message_count,created_at,updated_at,context_json
                    FROM agent_chat_session
                    WHERE context_json IS NOT NULL AND context_json <> '{}'
                    ORDER BY updated_at DESC LIMIT 80
                    """, (r, i) -> new SessionSummary(
                    r.getString(1), r.getString(2), r.getInt(3), r.getString(4), r.getString(5),
                    decode(r.getString(6), new TypeReference<>() {}, Map.of())
            ));
            for (SessionSummary s : recent) {
                if (s.context() != null && target.equals(String.valueOf(s.context().getOrDefault("scopeKey", "")))) {
                    return s;
                }
            }
            return null;
        });
    }

    public List<SessionSummary> listSessions(int limit) {
        return read(() -> db.query("""
                SELECT id,title,message_count,created_at,updated_at,context_json
                FROM agent_chat_session ORDER BY updated_at DESC LIMIT ?
                """, (r, i) -> new SessionSummary(
                r.getString(1), r.getString(2), r.getInt(3), r.getString(4), r.getString(5),
                decode(r.getString(6), new TypeReference<>() {}, Map.of())
        ), Math.max(1, Math.min(50, limit))));
    }

    public void deleteSession(String id) {
        write(() -> {
            db.update("DELETE FROM agent_chat_message WHERE session_id=?", id);
            db.update("DELETE FROM agent_action_proposal WHERE session_id=? AND status='PENDING'", id);
            db.update("DELETE FROM agent_chat_session WHERE id=?", id);
            return null;
        });
    }

    public ChatMessageDto appendMessage(String sessionId, String role, String content,
                                        List<ToolTrace> traces, List<AgentCard> cards,
                                        String tierUsed, String modelUsed) {
        return write(() -> {
            String id = UUID.randomUUID().toString();
            String at = now();
            List<ToolTrace> safeTraces = traces != null ? traces : List.of();
            List<AgentCard> safeCards = cards != null ? cards : List.of();
            db.update("""
                    INSERT INTO agent_chat_message(id,session_id,role,content,traces_json,cards_json,tier_used,model_used,created_at)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """, id, sessionId, role, Objects.toString(content, ""),
                    encode(safeTraces), encode(safeCards), tierUsed, modelUsed, at);
            db.update("""
                    UPDATE agent_chat_session SET message_count=message_count+1,updated_at=? WHERE id=?
                    """, at, sessionId);
            return new ChatMessageDto(id, sessionId, role, Objects.toString(content, ""),
                    safeTraces, safeCards, tierUsed, modelUsed, at);
        });
    }

    public List<ChatMessageDto> listMessages(String sessionId, int limit) {
        return listRecentMessages(sessionId, limit);
    }

    /** 按最新顺序截取最近 N 条消息后再按时间正序返回，避免长对话截断最新提问（B7）。 */
    public List<ChatMessageDto> listRecentMessages(String sessionId, int limit) {
        return read(() -> {
            List<ChatMessageDto> rows = db.query("""
                    SELECT id,session_id,role,content,traces_json,cards_json,tier_used,model_used,created_at
                    FROM agent_chat_message WHERE session_id=? ORDER BY created_at DESC,rowid DESC LIMIT ?
                    """, (r, i) -> new ChatMessageDto(
                    r.getString(1), r.getString(2), r.getString(3), r.getString(4),
                    decode(r.getString(5), new TypeReference<>() {}, List.of()),
                    decode(r.getString(6), new TypeReference<>() {}, List.of()),
                    r.getString(7), r.getString(8), r.getString(9)
            ), sessionId, Math.max(1, Math.min(200, limit)));
            List<ChatMessageDto> ordered = new ArrayList<>(rows);
            Collections.reverse(ordered);
            return ordered;
        });
    }

    public ProposalDto insertProposal(String sessionId, String type, String title, String summary, Map<String, Object> payload) {
        return write(() -> {
            String id = UUID.randomUUID().toString();
            String at = now();
            Map<String, Object> safePayload = payload != null ? payload : Map.of();
            db.update("""
                    INSERT INTO agent_action_proposal(id,session_id,proposal_type,title,summary,payload_json,status,created_at,updated_at)
                    VALUES (?,?,?,?,?,?,'PENDING',?,?)
                    """, id, sessionId, type, AgentEgressSanitizer.clip(title, 60),
                    AgentEgressSanitizer.clip(summary, 300), encode(safePayload), at, at);
            return new ProposalDto(id, sessionId, type, title, summary, safePayload, "PENDING", null, at, at);
        });
    }

    public ProposalDto findProposal(String id) {
        return read(() -> {
            var rows = db.query("""
                    SELECT id,session_id,proposal_type,title,summary,payload_json,status,applied_target_id,created_at,updated_at
                    FROM agent_action_proposal WHERE id=?
                    """, (r, i) -> new ProposalDto(
                    r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                    decode(r.getString(6), new TypeReference<>() {}, Map.of()),
                    r.getString(7), r.getString(8), r.getString(9), r.getString(10)
            ), id);
            return rows.isEmpty() ? null : rows.getFirst();
        });
    }

    public List<ProposalDto> listProposalsForSession(String sessionId) {
        return read(() -> db.query("""
                SELECT id,session_id,proposal_type,title,summary,payload_json,status,applied_target_id,created_at,updated_at
                FROM agent_action_proposal WHERE session_id=? ORDER BY created_at DESC
                """, (r, i) -> new ProposalDto(
                r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                decode(r.getString(6), new TypeReference<>() {}, Map.of()),
                r.getString(7), r.getString(8), r.getString(9), r.getString(10)
        ), sessionId));
    }

    public int countPendingProposals() {
        return read(() -> {
            Integer c = db.queryForObject("SELECT count(*) FROM agent_action_proposal WHERE status='PENDING'", Integer.class);
            return c != null ? c : 0;
        });
    }

    void markProposalStatus(String id, String expectedStatus, String newStatus, String targetId, String snapshotJson) {
        int updated = db.update("""
                UPDATE agent_action_proposal SET status=?,applied_target_id=?,applied_snapshot_json=?,updated_at=?
                WHERE id=? AND status=?
                """, newStatus, targetId, snapshotJson, now(), id, expectedStatus);
        if (updated == 0) {
            throw new ConflictException("该提案状态已更新，请刷新后再试");
        }
    }

    void markProposalApplied(String id, String expectedStatus, String title, String summary,
                             Map<String, Object> payload, String targetId, String snapshotJson) {
        int updated = db.update("""
                UPDATE agent_action_proposal
                SET title=?,summary=?,payload_json=?,status='APPLIED',applied_target_id=?,applied_snapshot_json=?,updated_at=?
                WHERE id=? AND status=?
                """, AgentEgressSanitizer.clip(title, 60), AgentEgressSanitizer.clip(summary, 300),
                encode(payload != null ? payload : Map.of()), targetId, snapshotJson, now(), id, expectedStatus);
        if (updated == 0) {
            throw new ConflictException("该提案状态已更新，请刷新后再试");
        }
    }

    String readProposalSnapshot(String id) {
        var rows = db.query("SELECT applied_snapshot_json FROM agent_action_proposal WHERE id=?",
                (r, i) -> r.getString(1), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
