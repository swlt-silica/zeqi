package com.zeqi.application.career;

import com.fasterxml.jackson.core.JsonProcessingException;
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
import java.util.List;
import java.util.function.Supplier;

import static com.zeqi.application.career.CareerModels.*;

@Component
class CareerStore {
    final JdbcTemplate db;
    final ObjectMapper json;
    private final PlatformTransactionManager tx;
    private final ObjectProvider<PlatformMonitorCoordinator> maintenance;

    CareerStore(DataSource ds, ObjectMapper json, PlatformTransactionManager tx,
                ObjectProvider<PlatformMonitorCoordinator> maintenance) {
        this.db = new JdbcTemplate(ds);
        this.json = json;
        this.tx = tx;
        this.maintenance = maintenance;
    }

    <T> T read(Supplier<T> action) {
        return new TransactionTemplate(tx).execute(s -> action.get());
    }

    long revision() {
        return db.queryForObject("SELECT revision FROM agent_user_state WHERE id=1", Long.class);
    }

    // One revision for the whole local workspace. A rollback cannot race an edit in another tab.
    <T> T write(Long expectedRevision, Supplier<T> action) {
        return ScoringWriteLock.executeInWriteTransaction(tx, () -> {
            var coordinator = maintenance.getIfAvailable();
            if (coordinator != null && coordinator.isMaintenanceFrozen()) {
                throw new Conflict("正在维护数据，请稍后重试");
            }
            db.update("UPDATE agent_user_state SET id=id WHERE 1=0");
        }, () -> {
            if (expectedRevision != null && revision() != expectedRevision) {
                throw new Conflict("职业资料已在其他页面更新，请刷新后再操作");
            }
            T result = action.get();
            db.update("UPDATE agent_user_state SET revision=revision+1,updated_at=? WHERE id=1", now());
            return result;
        });
    }

    static String now() { return LocalDateTime.now().toString(); }

    String encode(Object obj) {
        try { return json.writeValueAsString(obj); }
        catch (JsonProcessingException e) { throw new IllegalStateException("保存资料失败", e); }
    }

    <T> T decode(String text, Class<T> type) {
        try { return json.readValue(text, type); }
        catch (JsonProcessingException e) { throw new IllegalStateException("资料格式无法读取", e); }
    }

    <T> List<T> list(String text, Class<T> type) {
        try { return json.readValue(text, json.getTypeFactory().constructCollectionType(List.class, type)); }
        catch (JsonProcessingException e) { throw new IllegalStateException("资料列表无法读取", e); }
    }

    static String clean(String s, int max) {
        String v = s == null ? "" : s.strip();
        if (v.codePointCount(0, v.length()) > max) throw new IllegalArgumentException("输入内容不能超过 " + max + " 字");
        return v;
    }

    static String required(String s, int max) {
        String v = clean(s, max);
        if (v.isEmpty()) throw new IllegalArgumentException("请填写必要内容");
        return v;
    }

    List<Track> tracks() {
        return db.query("SELECT id,name FROM job_track ORDER BY priority,id", (r, i) -> new Track(r.getLong(1), r.getString(2)));
    }
}
