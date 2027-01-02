package com.zeqi.application.career;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import static com.zeqi.application.career.CareerPrivacy.sensitive;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;

import static com.zeqi.application.career.CareerModels.*;
import static com.zeqi.application.career.CareerStore.*;

@Service
@RequiredArgsConstructor
public class CareerTransferService {
    static final int MAX_BYTES=1024*1024;
    static final int MAX_ITEMS=500;
    private final CareerStore store;
    private final CareerDossierService dossiers;
    private final AgentMemoryService memory;
    private final CareerFactSelectorService selector;
    private final CareerSnapshotService snapshots;

    public enum Mode { MERGE, REPLACE }
    public record Item(Category category,String title,String content,String ttlTier,Scope reuseScope,
                       String trackName,String experienceAnchor,String reviewAfterAt,String expiresAt) {}
    public record Archive(int formatVersion,Profile profile,List<Item> entries) {}
    public record Result(int imported,int skipped,int personalOnly,String snapshotId) {}

    private static void checkFormat(String format) {
        if (!"json".equals(format) && !"md".equals(format)) throw new IllegalArgumentException("请选择 Markdown 或 JSON 文件");
    }

    public byte[] export(long revision,String format) {
        checkFormat(format);
        return store.read(() -> {
            if (store.revision()!=revision) throw new Conflict("资料已变化，请刷新后再导出");
            var current=dossiers.current();
            Profile profile=current==null ? null : current.profile();
            if (profile!=null && sensitive(store.json.valueToTree(profile)))
                throw new IllegalArgumentException("档案中可能有凭证或本机路径，请移除后再导出");
            var tracks=store.tracks();
            var entries=new ArrayList<Item>();
            String time=now();
            var valid=new HashSet<>(store.db.queryForList("""
                    SELECT id FROM agent_memory_item WHERE status='ACTIVE' AND valid_from<=?
                    AND (valid_to IS NULL OR valid_to>?) AND (expires_at IS NULL OR expires_at>?)
                    """,String.class,time,time,time));
            for (Entry entry:selector.entries()) {
                if (!valid.contains(entry.id()) || entry.needsRecheck()) continue;
                var meta=entry.factMeta();
                var track=tracks.stream().filter(t->Objects.equals(t.id(),entry.trackId())).findFirst();
                var item=new Item(entry.category(),entry.title(),entry.content(),entry.ttlTier(),
                        meta==null ? null : meta.reuseScope(),track.map(Track::name).orElse(null),
                        meta==null ? null : meta.experienceAnchor(),entry.reviewAfterAt(),entry.expiresAt());
                if (sensitive(store.json.valueToTree(item)))
                    throw new IllegalArgumentException("记忆中可能有凭证或本机路径，请移除后再导出");
                entries.add(item);
            }
            if (entries.size()>MAX_ITEMS) throw new IllegalArgumentException("单份文件最多保存 500 条记录");
            if (profile==null && entries.isEmpty()) throw new IllegalArgumentException("还没有可导出的档案或有效记录");
            var archive=new Archive(1,profile,entries);
            String json=store.encode(archive);
            String data="md".equals(format) ? markdown(archive,json) : json;
            byte[] bytes=data.getBytes(StandardCharsets.UTF_8);
            if (bytes.length>MAX_BYTES) throw new IllegalArgumentException("导出内容超过 1 MB，请先精简资料");
            return bytes;
        });
    }

    private static final String START="\n## 恢复数据\n\n~~~json\n";
    private static String markdown(Archive archive,String json) {
        var out=new StringBuilder("# 择栖职业资料\n\n以下为阅读摘要，跨设备导入以文末恢复数据为准。请妥善保管本文件。\n");
        if (archive.profile()!=null) {
            var p=archive.profile();
            out.append("\n## 职业档案\n\n").append(p.stageSummary()).append("\n\n").append(p.skillAssets().strengths()).append("\n");
            for (var direction:p.targetDirections()) out.append("\n- ").append(direction.name());
        }
        for (var item:archive.entries()) {
            out.append("\n\n## ").append(item.title()).append("\n\n").append(item.content());
        }
        return out.append(START).append(json).append("\n~~~\n").toString();
    }

    private Archive read(byte[] bytes,String format) {
        checkFormat(format);
        if (bytes.length==0 || bytes.length>MAX_BYTES) throw new IllegalArgumentException("文件不能为空或超过 1 MB");
        Archive data;
        try {
            String text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                    .replace("\r\n","\n").strip();
            if (text.startsWith("\uFEFF")) text=text.substring(1);
            if ("md".equals(format)) {
                int start=text.lastIndexOf(START);
                if (start<0 || !text.endsWith("\n~~~")) throw new IllegalArgumentException("请选择由择栖导出的 Markdown 资料");
                int from=start+START.length(), to=text.length()-4;
                if (from>=to) throw new IllegalArgumentException("Markdown 文件缺少恢复数据，请重新导出");
                text=text.substring(from,to);
            }
            data=store.json.readerFor(Archive.class)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                    .readValue(text);
        } catch (CharacterCodingException | JsonProcessingException e) {
            throw new IllegalArgumentException("无法读取职业资料，请核对文件格式和内容");
        }
        if (data==null || data.formatVersion()!=1 || data.entries()==null
                || (data.profile()==null && data.entries().isEmpty())) throw new IllegalArgumentException("资料为空或版本不兼容");
        if (data.entries().size()>MAX_ITEMS) throw new IllegalArgumentException("一次最多导入 500 条记录");
        if (sensitive(store.json.valueToTree(data))) throw new IllegalArgumentException("文件包含凭证或本机路径，已停止导入");
        return data;
    }

    private static String date(String raw) {
        if (raw==null) return null;
        try { return LocalDateTime.parse(raw).toString(); }
        catch (DateTimeParseException e) { throw new IllegalArgumentException("记忆日期格式有误"); }
    }

    public Result apply(long revision,Mode mode,String format,byte[] bytes) {
        if (mode==null) throw new IllegalArgumentException("请选择合并或替换");
        Archive data=read(bytes,format);
        return store.write(revision,()->{
            var tracks=store.tracks();
            String before=snapshots.capture("AUTO_PRE_IMPORT","导入前自动保存");
            boolean replace=mode==Mode.REPLACE;
            dossiers.importProfile(data.profile(),replace);
            if (replace) store.db.update("DELETE FROM agent_memory_item WHERE locked=0 AND status IN ('ACTIVE','PROPOSED')");
            var rejectedFp=new HashSet<>(store.db.queryForList("""
                    SELECT content_fingerprint FROM agent_memory_item WHERE status='REJECTED'
                    """,String.class));
            // 不同任职可能有相同的要点，只有经历归属也相同才视作重复。
            var keep=new HashSet<List<String>>();
            for (var local:selector.entries()) {
                keep.add(List.of(local.category().name(), AgentMemoryService.fingerprint(local.content()),
                        local.factMeta()==null ? "" : Objects.toString(local.factMeta().experienceAnchor(),"")));
            }
            int added=0,personal=0;
            String time=now();
            for (Item item:data.entries()) {
                if (item==null || item.category()==null) throw new IllegalArgumentException("记录缺少类别");
                String fp=AgentMemoryService.fingerprint(required(item.content(),400));
                String expiry=date(item.expiresAt()),review=date(item.reviewAfterAt());
                String anchor=item.category()==Category.CAREER_FACT ? clean(item.experienceAnchor(),160) : "";
                if (rejectedFp.contains(fp) || !keep.add(List.of(item.category().name(),fp,anchor))
                        || (expiry!=null && expiry.compareTo(time)<=0)) continue;
                Scope scope=Objects.requireNonNullElse(item.reuseScope(),Scope.PERSONAL_ONLY);
                Long trackId=null;
                if (scope==Scope.TRACK_ONLY) {
                    var matching=tracks.stream().filter(t->t.name().equalsIgnoreCase(item.trackName())).toList();
                    if (matching.size()==1) trackId=matching.getFirst().id();
                    else { scope=Scope.PERSONAL_ONLY; personal++; }
                }
                String id=memory.importPending(new EntryInput(item.category(),item.title(),item.content(),item.ttlTier(),
                        trackId,scope,null,item.experienceAnchor(),null));
                if (id==null) continue;
                if (item.category()!=Category.CAREER_FACT) {
                    if (expiry!=null && "EPHEMERAL".equals(item.ttlTier()))
                        store.db.update("UPDATE agent_memory_item SET expires_at=min(expires_at,?) WHERE id=?",expiry,id);
                    if (review!=null && "STAGE".equals(item.ttlTier()))
                        store.db.update("UPDATE agent_memory_item SET review_after_at=min(review_after_at,?) WHERE id=?",review,id);
                }
                added++;
            }
            if (replace && added==0 && data.profile()==null)
                throw new IllegalArgumentException("文件中没有可替换的有效资料，已保留本机记录");
            return new Result(added,data.entries().size()-added,personal,before);
        });
    }
}
