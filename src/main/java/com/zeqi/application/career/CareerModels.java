package com.zeqi.application.career;

import java.util.List;

/** UI and the resume engine use the same typed, local contract. */
public final class CareerModels {
    private CareerModels() {}

    public record Skills(String strengths, String gaps) {}
    public record Direction(String name, List<String> preferredJobNatures, String priority) {}
    public record Salary(String unit, Integer min, Integer max) {}
    public record Roadmap(String nearTerm, String longTerm) {}
    public record Profile(String stageSummary, Skills skillAssets, List<Direction> targetDirections,
                          List<Salary> marketAnchor, Roadmap actionRoadmap) {}
    public record Dossier(long version, Profile profile, List<Long> linkedTrackIds, List<String> lockedSections,
                          String changeSummary, String updatedAt) {}
    public record Track(long id, String name, boolean enabled, boolean isDefault, String city,
                        Integer salaryMinK, Integer salaryMaxK, List<String> jobNatures, Long resumeId) {}
    public record Master(long id, String title, String updatedAt, boolean active,
                         String summaryText, List<String> skills, List<String> roles,
                         Integer yearsOfExperience, String degree, String homeCity) {}
    public record AiProfileDraft(String stageSummary, String strengths, String gaps,
                                 long sourceMasterId, String sourceMasterTitle, String modelUsed) {}

    public enum Scope { ALL_RELATED, TRACK_ONLY, PERSONAL_ONLY }
    public enum Origin { RESUME_EXTRACTED, USER_MANUAL, QA_CONFIRMED, AI_PROPOSED }
    public enum Category {
        CAREER_FACT, PROFILE_STAGE, PREFERENCE_EXPLICIT, PREFERENCE_IMPLICIT, RESUME_EVOLUTION, CAREER_CONCERN,
        MARKET_INSIGHT, SEARCH_STRATEGY, FOLLOW_UP, SESSION_SUMMARY;

        public String owner() {
            return switch (this) {
                case MARKET_INSIGHT, SEARCH_STRATEGY, FOLLOW_UP, SESSION_SUMMARY -> "AGENT";
                default -> "USER";
            };
        }
    }
    public record FactMeta(Long sourceResumeId, String sourceResumeUpdatedAt, String experienceAnchor,
                           String originalSnippet, Origin factOrigin, Scope reuseScope) {}
    public record EntryInput(Category category, String title, String content, String ttlTier,
                             Long trackId, Scope reuseScope, Long sourceResumeId,
                             String experienceAnchor, String originalSnippet) {}
    public record Entry(String id, String ownerScope, Category category, String status, String ttlTier,
                        Long trackId, String title, String content, FactMeta factMeta, String sourceType,
                        boolean locked, String updatedAt, String reviewAfterAt, String expiresAt, boolean needsRecheck) {}
    public record Selection(List<Entry> usable, List<Entry> needsRecheck) {}
    public record Snapshot(String id, String triggerType, String summary, int itemCount, String createdAt) {}
    public record Workspace(long revision, String observedAt, Dossier current, List<Dossier> history, List<Track> tracks,
                            List<Master> masters, List<Entry> entries, List<Snapshot> snapshots,
                            CareerFeedbackService.Health health, boolean aiConfigured) {}

    public static class Conflict extends RuntimeException {
        public Conflict(String message) { super(message); }
    }
}
