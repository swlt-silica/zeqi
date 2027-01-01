package com.zeqi.application.scoring.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.dto.ResumeModels;
import com.zeqi.application.scoring.dto.ResumeModels.*;
import com.zeqi.application.scoring.entity.UserResumeEntity;
import com.zeqi.application.scoring.mapper.UserResumeMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;
import java.util.*;

/** 同一行中的候选与已采纳版本。只在短写事务内换版，生成、预览不改投递内容。 */
final class TailorWorkspace {
    private final UserResumeService resumes;
    private final UserResumeMapper mapper;
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

    TailorWorkspace(UserResumeService resumes, UserResumeMapper mapper) {
        this.resumes = resumes;
        this.mapper = mapper;
    }

    static void checkVersion(UserResumeEntity row, LocalDateTime expected) {
        if (row == null || expected == null || !expected.equals(row.getUpdatedAt())) throw new ResumeVersionConflictException();
    }

    static boolean accepted(UserResumeEntity row) {
        return !Integer.valueOf(0).equals(row.getHasAccepted());
    }

    static void requireTailored(UserResumeEntity row) {
        if (row == null || !ResumeModels.KIND_TAILORED.equals(row.getResumeKind())) {
            throw new IllegalArgumentException("请先选择一份优化稿");
        }
    }

    UserResumeEntity find(Long masterId, String mode, String platform, Long jobId, Long trackId, Long id) {
        if (id != null) {
            UserResumeEntity row = mapper.selectById(id);
            if (row == null) throw new ResumeVersionConflictException();
            requireTailored(row);
            if (!Objects.equals(jobId, row.getTargetJobId()) || !Objects.equals(trackId, row.getTargetTrackId())
                    || !Objects.equals(UserResumeService.normalizeTailorPlatform(platform,jobId),
                        UserResumeService.normalizeTailorPlatform(row.getTargetPlatform(),jobId))
                    || (row.getTailorMode() != null && !row.getTailorMode().equals(mode))
                    || (jobId == null && !Objects.equals(masterId, row.getParentResumeId()))) {
                throw new IllegalArgumentException("优化稿与来源或求职方向不一致");
            }
            return row;
        }
        if (jobId != null) return resumes.findTailorWorkspaceForJob(platform, jobId, trackId);
        if (!"GENERAL".equals(mode) && !"TRACK".equals(mode)) return null;
        return mapper.selectOne(new QueryWrapper<UserResumeEntity>().eq("resume_kind", "TAILORED")
                .eq("is_default_for_job", 1).eq("tailor_mode", mode).eq("parent_resume_id", masterId)
                .eq(trackId != null, "target_track_id", trackId).isNull(trackId == null,"target_track_id"));
    }

    private static String encode(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static <T> T decode(String raw, Class<T> type) {
        try { return JSON.readValue(raw, type); }
        catch (IOException e) { throw new IllegalStateException("版本记录无法读取，已保留原稿", e); }
    }

    static ResumeTailorWorkbenchDto pending(UserResumeEntity row) {
        if (row == null || row.getPendingCandidateJson() == null) return null;
        return decode(row.getPendingCandidateJson(), ResumeTailorWorkbenchDto.class);
    }

    static String modeOf(UserResumeEntity row) {
        return Objects.requireNonNullElse(row.getTailorMode(), row.getTargetJobId() == null ? "CUSTOM" : "JOB");
    }

    private void checkSource(ResumeTailorWorkbenchDto dto) {
        if (!resumes.sourceVersionsMatch(dto)) {
            throw new ResumeVersionConflictException("来源母版已经变更，请核对并重新生成");
        }
    }

    UserResumeService.ResumeDetailResult stage(Long masterId, SaveTailoredResumeRequest req) {
        var dto = Objects.requireNonNull(req.getTailorReport(), "缺少候选稿");
        req.setTargetPlatform(UserResumeService.normalizeTailorPlatform(req.getTargetPlatform(),req.getTargetJobId()));
        dto.setTargetPlatform(UserResumeService.normalizeTailorPlatform(dto.getTargetPlatform(),dto.getTargetJobId()));
        String mode = Objects.requireNonNullElse(dto.getMode(), req.getTargetJobId() == null ? "CUSTOM" : "JOB");
        if (!Set.of("CUSTOM","JOB","TRACK","GENERAL").contains(mode)
                || "JOB".equals(mode) != (req.getTargetJobId() != null)
                || !Objects.equals(masterId, dto.getSourceResumeId())
                || !Objects.equals(req.getTargetTrackId(),dto.getTargetTrackId())
                || !Objects.equals(req.getTargetPlatform(),dto.getTargetPlatform())
                || !Objects.equals(req.getTargetJobId(),dto.getTargetJobId())) {
            throw new IllegalArgumentException("无法确定候选稿归属");
        }
        dto.setMode(mode);
        dto.setTailoredMarkdown(req.isAllowBlankMarkdown() && Objects.toString(req.getTailoredMarkdown(),"").isBlank()
                ? "" : checkedMarkdown(req.getTailoredMarkdown()));
        dto.setTailoredGreeting(ResumeSanitizer.sanitizeForExternalAi(Objects.toString(req.getSummaryText(), "")));
        return resumes.inResumeWrite(() -> {
            if (req.getBeforeCandidateWrite()!=null) req.getBeforeCandidateWrite().run();
            checkSource(dto);
            resumes.checkTrack(req.getTargetTrackId());
            var row = find(masterId, mode, req.getTargetPlatform(), req.getTargetJobId(), req.getTargetTrackId(), req.getOverwriteResumeId());
            if (row == null) {
                if (req.getExpectedUpdatedAt() != null || req.getOverwriteResumeId() != null) throw new ResumeVersionConflictException();
                row = new UserResumeEntity();
                String title = req.getTitle();
                if (title == null || title.isBlank()) title = String.join(" · ",
                        java.util.stream.Stream.of(req.getTargetCompanyName(),req.getTargetJobTitle())
                                .filter(v -> v != null && !v.isBlank()).toList());
                if (title.isBlank()) title = "简历优化";
                row.setTitle(title.substring(0, Math.min(60,title.length())));
                row.setResumeKind("TAILORED");
                row.setParentResumeId(masterId);
                row.setTargetJobId(req.getTargetJobId());
                row.setTargetPlatform(req.getTargetPlatform());
                row.setTargetTrackId(req.getTargetTrackId());
                row.setTargetCompanyName(req.getTargetCompanyName());
                row.setTargetJobTitle(req.getTargetJobTitle());
                row.setTailorMode(mode);
                row.setHasAccepted(0);
                row.setDefaultForJob(1);
                row.setFileName("候选简历.md");
                row.setFileExt("md");
                row.setFileSha256("");
                row.setFileSize(0L);
                row.setRelativePath("pending");
                row.setStructuredMarkdown("");
                row.setSummaryText("");
                row.setCreatedAt(resumes.nextUpdatedAt(null));
                row.setUpdatedAt(row.getCreatedAt());
                mapper.insert(row);
                row.setRelativePath(row.getId()+"/source.md");
            } else {
                if (req.isRejectIfExisting()) throw new ResumeVersionConflictException();
                checkVersion(row, req.getExpectedUpdatedAt());
                row.setUpdatedAt(resumes.nextUpdatedAt(row.getUpdatedAt()));
            }
            // 不修改调用方持有的重试基线，直到数据库确认落盘。
            var stored = decode(encode(dto),ResumeTailorWorkbenchDto.class);
            stored.setSavedResumeId(row.getId());
            stored.setExpectedTailoredUpdatedAt(row.getUpdatedAt());
            stored.setRejectExistingTailored(false);
            row.setTargetPlatform(req.getTargetPlatform());
            row.setPendingCandidateJson(encode(stored));
            mapper.updateById(row);
            return resumes.getResumeDetail(row.getId());
        });
    }

    private record Snapshot(String markdown, String greeting, String report, String profile,
                            Long parentId, String title, String imagePath) {}

    static String snapshot(UserResumeEntity row) {
        return encode(new Snapshot(row.getStructuredMarkdown(), row.getSummaryText(), row.getTailorReportJson(),
                row.getParsedProfileJson(), row.getParentResumeId(), row.getTitle(), row.getImageRelativePath()));
    }

    static String checkedMarkdown(String markdown) {
        String text = ResumeSanitizer.sanitizeForExternalAi(Objects.toString(markdown, "").strip());
        if (text.isBlank()) throw new IllegalArgumentException("请先填写简历正文");
        if (text.length() > ResumeModels.MAX_STRUCTURED_MARKDOWN_LEN)
            throw new IllegalArgumentException("正文过长，请精简内容后重试，原文未被截断");
        return text;
    }

    UserResumeService.ResumeDetailResult change(Long id, String action, VersionAction request) {
        return resumes.inResumeWrite(() -> {
            var row = mapper.selectById(id);
            checkVersion(row, request.expectedUpdatedAt());
            requireTailored(row);
            var draft = pending(row);
            var now = resumes.nextUpdatedAt(row.getUpdatedAt());
            var patch = new UpdateWrapper<UserResumeEntity>().eq("id", id).set("updated_at", now);
            switch (action) {
                case "discard" -> {
                    if (draft == null) throw new ResumeVersionConflictException();
                    if (!accepted(row)) {
                        if (row.getTargetJobId()!=null && Integer.valueOf(1).equals(row.getDefaultForJob()))
                            mapper.dismissTailor(UserResumeService.normalizeTailorPlatform(row.getTargetPlatform(),row.getTargetJobId()),
                                    row.getTargetJobId(),row.getTargetTrackId());
                        mapper.deleteById(id);
                        return null;
                    }
                    patch.set("pending_candidate_json",null);
                }
                case "edit", "accept" -> {
                    if (draft == null) throw new ResumeVersionConflictException();
                    if (request.markdown()!=null) draft.setTailoredMarkdown(checkedMarkdown(request.markdown()));
                    if (request.greeting()!=null) draft.setTailoredGreeting(ResumeSanitizer.sanitizeForExternalAi(request.greeting().strip()));
                    draft.setExpectedTailoredUpdatedAt(now);
                    if ("edit".equals(action)) {
                        patch.set("pending_candidate_json", encode(draft));
                    } else {
                        checkSource(draft);
                        draft.setTailoredMarkdown(checkedMarkdown(draft.getTailoredMarkdown()));
                        if (accepted(row)) patch.set("previous_accepted_snapshot_json",snapshot(row));
                        patch.set("pending_candidate_json",null).set("has_accepted",1)
                                .set("parent_resume_id",draft.getSourceResumeId()).set("tailor_report_json",encode(draft));
                        publish(row, patch, row.getTitle(), draft.getTailoredMarkdown(), draft.getTailoredGreeting(), null, now);
                    }
                }
                case "rollback" -> {
                    if (row.getPreviousAcceptedSnapshotJson()==null || draft!=null)
                        throw new IllegalArgumentException("请先处理候选草稿，并确认存在上一版定稿");
                    var old = decode(row.getPreviousAcceptedSnapshotJson(),Snapshot.class);
                    patch.set("previous_accepted_snapshot_json",null).set("tailor_report_json",old.report())
                            .set("title", old.title()).set("parent_resume_id",old.parentId());
                    publish(row,patch,old.title(),old.markdown(),old.greeting(),old.profile(),now);
                }
                case "copy", "master" -> {
                    if (!accepted(row)) throw new IllegalArgumentException("请先采纳候选稿");
                    if ("master".equals(action) && !Set.of("GENERAL","TRACK").contains(modeOf(row)))
                        throw new IllegalArgumentException("仅通用和方向优化稿可另存为母版");
                    try { return resumes.duplicateVersion(row,request.title(),"master".equals(action)); }
                    catch (IOException e) { throw new UncheckedIOException(e); }
                }
                default -> throw new IllegalArgumentException("不支持的操作");
            }
            mapper.update(null,patch);
            return resumes.getResumeDetail(id);
        });
    }

    static String downloadName(String title) {
        return title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_")+".md";
    }

    private void publish(UserResumeEntity row, UpdateWrapper<UserResumeEntity> patch, String title, String text,
                         String greeting, String originalProfile, LocalDateTime now) {
        var payload = originalProfile == null ? new StoredParsePayload() : decode(originalProfile,StoredParsePayload.class);
        var draft = payload.getDraft() != null ? payload.getDraft() : new ParsedResumeDraftDto();
        draft.setStructuredMarkdown(text);
        draft.setSummaryText(greeting);
        payload.setDraft(draft);
        var report = ResumeSanitizer.sanitizeResumeWithReport(text);
        payload.setSanitizeSummary(report.summary());
        // 图简不随正文隐式重绘。即使回滚后路径相同，也必须重新核对图片版本。
        payload.setMarkdownUpdatedAt(resumes.resolveMarkdownUpdatedAtAfterImage(row,now));
        patch.set("structured_markdown",text).set("raw_text",text).set("sanitized_text",text)
                .set("summary_text",greeting).set("parsed_profile_json",encode(payload))
                .set("masked_count",report.summary().getTotalMasked()).set("file_name",downloadName(title));
        resumes.writeVersionFile(row,patch,text);
    }
}
