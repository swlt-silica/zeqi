package com.zeqi.application.agent;

import java.util.List;
import java.util.Map;

/** M4 择栖参谋统一数据契约。 */
public final class AgentModels {
    private AgentModels() {}

    public enum RuntimeTier {
        NATIVE_TOOLS,
        JSON_PLAN,
        DETERMINISTIC_FALLBACK,
        ZERO_KEY
    }

    public enum AuthLevel {
        L1_AUTO_READ,
        L2_EXPLICIT_WRITE,
        L3_UI_HANDOFF
    }

    public record ToolTrace(
            String toolName,
            String label,
            String authLevel,
            boolean ok,
            long elapsedMs
    ) {}

    public record AgentCard(
            String type,
            Map<String, Object> payload
    ) {}

    public record ProposalDto(
            String id,
            String sessionId,
            String proposalType,
            String title,
            String summary,
            Map<String, Object> payload,
            String status,
            String appliedTargetId,
            String createdAt,
            String updatedAt
    ) {}

    public record SessionSummary(
            String id,
            String title,
            int messageCount,
            String createdAt,
            String updatedAt,
            Map<String, Object> context
    ) {
        public SessionSummary(String id, String title, int messageCount, String createdAt, String updatedAt) {
            this(id, title, messageCount, createdAt, updatedAt, Map.of());
        }
    }

    public record ChatMessageDto(
            String id,
            String sessionId,
            String role,
            String content,
            List<ToolTrace> traces,
            List<AgentCard> cards,
            String tierUsed,
            String modelUsed,
            String createdAt
    ) {}

    public record SessionDetail(
            SessionSummary session,
            List<ChatMessageDto> messages,
            List<ProposalDto> proposals
    ) {}

    public record TurnResult(
            String sessionId,
            String messageId,
            String reply,
            RuntimeTier tierUsed,
            String modelUsed,
            List<ToolTrace> traces,
            List<AgentCard> cards,
            boolean cancelled,
            String warning
    ) {}

    public record ChatAttachmentInput(
            String kind,
            String name,
            String mimeType,
            String dataUrl,
            String text
    ) {}

    public record ExtractedAttachmentDto(
            String fileName,
            String fileExt,
            int charCount,
            String text,
            List<String> warnings
    ) {}

    public record ChatRequest(
            String sessionId,
            String message,
            String sceneHint,
            String platform,
            Long jobId,
            Long trackId,
            Long resumeId,
            Long workspaceId,
            String expectedUpdatedAt,
            String questionId,
            List<ChatAttachmentInput> attachments,
            String companyName,
            String scopeKey,
            String industry,
            String city,
            String contextLabel,
            String draftStage
    ) {
        public ChatRequest(String sessionId, String message, String sceneHint,
                           String platform, Long jobId, Long trackId, Long resumeId) {
            this(sessionId, message, sceneHint, platform, jobId, trackId, resumeId,
                    null, null, null, null, null, null, null, null, null, null);
        }

        public ChatRequest(String sessionId, String message, String sceneHint,
                           String platform, Long jobId, Long trackId, Long resumeId,
                           Long workspaceId, String expectedUpdatedAt, String questionId) {
            this(sessionId, message, sceneHint, platform, jobId, trackId, resumeId,
                    workspaceId, expectedUpdatedAt, questionId, null, null, null, null, null, null, null);
        }

        public ChatRequest(String sessionId, String message, String sceneHint,
                           String platform, Long jobId, Long trackId, Long resumeId,
                           Long workspaceId, String expectedUpdatedAt, String questionId,
                           List<ChatAttachmentInput> attachments) {
            this(sessionId, message, sceneHint, platform, jobId, trackId, resumeId,
                    workspaceId, expectedUpdatedAt, questionId, attachments, null, null, null, null, null, null);
        }

        public ChatRequest(String sessionId, String message, String sceneHint,
                           String platform, Long jobId, Long trackId, Long resumeId,
                           Long workspaceId, String expectedUpdatedAt, String questionId,
                           List<ChatAttachmentInput> attachments, String companyName, String scopeKey) {
            this(sessionId, message, sceneHint, platform, jobId, trackId, resumeId,
                    workspaceId, expectedUpdatedAt, questionId, attachments, companyName, scopeKey, null, null, null, null);
        }

        public ChatRequest(String sessionId, String message, String sceneHint,
                           String platform, Long jobId, Long trackId, Long resumeId,
                           Long workspaceId, String expectedUpdatedAt, String questionId,
                           List<ChatAttachmentInput> attachments, String companyName, String scopeKey,
                           String industry, String city, String contextLabel) {
            this(sessionId, message, sceneHint, platform, jobId, trackId, resumeId,
                    workspaceId, expectedUpdatedAt, questionId, attachments, companyName, scopeKey,
                    industry, city, contextLabel, null);
        }
    }

    public record WorkbenchHighlight(
            String kind,
            String title,
            String detail,
            String actionLabel,
            String actionType,
            String href,
            String promptText
    ) {}

    public record WorkbenchProgressItem(
            String kind,
            String platform,
            Long jobId,
            Long trackId,
            String company,
            String title,
            String summary,
            String actionLabel,
            String actionType,
            String href,
            String promptText
    ) {}

    public record WorkbenchBrief(
            String greeting,
            String headline,
            boolean aiConfigured,
            boolean agentEnabled,
            String activeModelName,
            long dailyTokenBudget,
            long todayAgentTokens,
            int masterCount,
            int tailoredCount,
            int trackCount,
            int activeMemoryCount,
            String activeMasterTitle,
            int recentJobsCount,
            int highScoreJobsCount,
            int riskJobsCount,
            int pendingProposalsCount,
            List<WorkbenchHighlight> highlights,
            List<WorkbenchProgressItem> recentProgress,
            List<SessionSummary> recentSessions
    ) {}

    public static class BudgetExceededException extends RuntimeException {
        public BudgetExceededException(String message) { super(message); }
    }

    public static class ConflictException extends RuntimeException {
        public ConflictException(String message) { super(message); }
    }
}
