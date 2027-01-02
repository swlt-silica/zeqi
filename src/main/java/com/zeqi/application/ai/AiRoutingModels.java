package com.zeqi.application.ai;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * T-31 统一 AI 模型池、分场景路由与本地用量账本共享领域模型。
 */
public final class AiRoutingModels {

    private AiRoutingModels() {}

    public enum AiScene {
        DEEP_ANALYSIS("深度研判与面试攻略", "岗位 Stage 1 深度打分、增量重评、Stage 2 面试攻略与 STAR 腹稿", true),
        WEB_SEARCH("公司原生联网背调", "公司实时联网背调与无草稿原生联网测试（独立拆分，可与深度研判分用不同模型）", true),
        RESUME_OPTIMIZE("简历解析与逐岗优化", "简历结构化解析、逐岗改写建议、方向匹配与 Stage 3 岗位简历微调", true),
        QUICK_ASSIST("快捷辅助与摘要", "沟通草稿、自动打招呼、探索摘要、行情样本摘要、新词提炼与央国企附件筛岗", true),
        OFFER_DECISION("谈薪与多 Offer 权衡", "谈薪策略卡与多 Offer 横向决策报告", true),
        VISION_EXTRACT("截图识图提炼", "聊天、面试与背调截图识图结构化提取", true),
        AGENT_CHAT("择栖参谋对话", "择栖参谋多轮问答、工具规划与看图分析", true),
        MEMORY_CONSOLIDATE("后台记忆提炼与压缩", "v1.3.0 异步长期记忆提炼与压缩（推荐低价/免费快模型）", false);

        private final String displayName;
        private final String description;
        private final boolean visibleInT31;

        AiScene(String displayName, String description, boolean visibleInT31) {
            this.displayName = displayName;
            this.description = description;
            this.visibleInT31 = visibleInT31;
        }

        public String displayName() { return displayName; }
        public String description() { return description; }
        public boolean visibleInT31() { return visibleInT31; }

        public static AiScene fromKey(String raw) {
            if (raw == null || raw.isBlank()) return null;
            try {
                return AiScene.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
    }

    public enum AiProtocol {
        OPENAI_COMPAT(true, false),
        OLLAMA(true, true),
        ANTHROPIC(false, false),
        GEMINI(false, false);

        private final boolean supportedInT31;
        private final boolean allowsBlankApiKey;

        AiProtocol(boolean supportedInT31, boolean allowsBlankApiKey) {
            this.supportedInT31 = supportedInT31;
            this.allowsBlankApiKey = allowsBlankApiKey;
        }

        public boolean supportedInT31() { return supportedInT31; }
        public boolean allowsBlankApiKey() { return allowsBlankApiKey; }

        public static AiProtocol parseOrDefault(String raw) {
            if (raw == null || raw.isBlank()) return OPENAI_COMPAT;
            try {
                return AiProtocol.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return OPENAI_COMPAT;
            }
        }

        public static AiProtocol parseStrict(String raw) {
            if (raw == null || raw.isBlank()) return OPENAI_COMPAT;
            try {
                return AiProtocol.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("不支持的接入协议: " + raw);
            }
        }
    }

    public enum ProxyMode {
        FOLLOW_GLOBAL,
        DIRECT,
        CUSTOM;

        public static ProxyMode parseOrDefault(String raw) {
            if (raw == null || raw.isBlank()) return FOLLOW_GLOBAL;
            try {
                return ProxyMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return FOLLOW_GLOBAL;
            }
        }

        public static ProxyMode parseStrict(String raw) {
            if (raw == null || raw.isBlank()) return FOLLOW_GLOBAL;
            try {
                return ProxyMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("不支持的代理模式: " + raw);
            }
        }
    }

    /**
     * 显式代理指令：解决现网传 null/空串被环境变量 AI_PROXY 穿透的问题。
     */
    public record ProxyDirective(ProxyMode mode, String customProxyUrl) {
        public static ProxyDirective direct() {
            return new ProxyDirective(ProxyMode.DIRECT, "");
        }

        public static ProxyDirective followGlobal() {
            return new ProxyDirective(ProxyMode.FOLLOW_GLOBAL, "");
        }

        public static ProxyDirective custom(String proxyUrl) {
            String trimmed = proxyUrl != null ? proxyUrl.trim() : "";
            return trimmed.isEmpty() ? direct() : new ProxyDirective(ProxyMode.CUSTOM, trimmed);
        }

        public static ProxyDirective fromLegacyOverride(String overrideProxy) {
            if (overrideProxy == null) {
                return followGlobal();
            }
            String trimmed = overrideProxy.trim();
            return trimmed.isEmpty() ? followGlobal() : custom(trimmed);
        }
    }

    public enum FallbackMode {
        OFF,
        SPECIFIC,
        POOL_AUTO;

        public static FallbackMode parseOrDefault(String raw) {
            if (raw == null || raw.isBlank()) return OFF;
            try {
                return FallbackMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return OFF;
            }
        }

        public static FallbackMode parseStrict(String raw) {
            if (raw == null || raw.isBlank()) return OFF;
            try {
                return FallbackMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("不支持的兜底模式: " + raw);
            }
        }
    }

    public enum ApiKeyAction {
        KEEP,
        REPLACE,
        CLEAR;

        public static ApiKeyAction parseStrict(String raw, boolean isUpdate) {
            if (raw == null || raw.isBlank()) {
                return isUpdate ? KEEP : REPLACE;
            }
            try {
                return ApiKeyAction.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("不支持的密钥操作类型: " + raw);
            }
        }
    }

    public enum HealthStatus {
        HEALTHY,
        COOLDOWN,
        QUOTA_EXHAUSTED
    }

    public record HealthSnapshot(
            HealthStatus status,
            long cooldownRemainingSeconds,
            int consecutiveFailures,
            String lastErrorCode
    ) {
        public static HealthSnapshot healthy() {
            return new HealthSnapshot(HealthStatus.HEALTHY, 0L, 0, null);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ProviderCapabilities {
        private Boolean supportsNativeSearch;
        private Boolean supportsVision;
        private Boolean supportsTools;
        private Boolean supportsStreaming;
        private Boolean supportsEmbedding;
        private Boolean isFreeOrLocal;

        public static ProviderCapabilities empty() {
            return ProviderCapabilities.builder().build();
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ModelMetaOverride {
        private Double inputPricePer1m;
        private Double outputPricePer1m;
        private String currency;
        private Boolean supportsNativeSearch;
        private Boolean supportsVision;
        private Boolean supportsTools;
    }

    /**
     * 单个解析后的可执行 AI 端点，强制屏蔽 apiKey 与自定义请求头值防止日志或异常泄露。
     */
    public record ResolvedAiTarget(
            String providerId,
            String providerName,
            AiProtocol protocol,
            String baseUrl,
            String apiKey,
            String model,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            ProviderCapabilities capabilities,
            Double inputPricePer1m,
            Double outputPricePer1m,
            String currency,
            Map<String, String> customHeaders
    ) {
        public ResolvedAiTarget {
            customHeaders = (customHeaders == null || customHeaders.isEmpty())
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(customHeaders));
        }

        public ResolvedAiTarget(
                String providerId,
                String providerName,
                AiProtocol protocol,
                String baseUrl,
                String apiKey,
                String model,
                ProxyDirective proxyDirective,
                String reasoningEffort,
                ProviderCapabilities capabilities,
                Double inputPricePer1m,
                Double outputPricePer1m,
                String currency
        ) {
            this(providerId, providerName, protocol, baseUrl, apiKey, model,
                    proxyDirective, reasoningEffort, capabilities, inputPricePer1m, outputPricePer1m, currency, Map.of());
        }

        public boolean isFreeOrLocal() {
            return (capabilities != null && Boolean.TRUE.equals(capabilities.getIsFreeOrLocal()))
                    || protocol == AiProtocol.OLLAMA;
        }

        public boolean allowsBlankKey() {
            return protocol == AiProtocol.OLLAMA;
        }

        @Override
        public String toString() {
            return "ResolvedAiTarget[providerId=" + providerId
                    + ", providerName=" + providerName
                    + ", protocol=" + protocol
                    + ", baseUrl=" + baseUrl
                    + ", model=" + model
                    + ", proxyMode=" + (proxyDirective != null ? proxyDirective.mode() : null)
                    + ", effort=" + reasoningEffort
                    + (customHeaders != null && !customHeaders.isEmpty() ? ", customHeaderCount=" + customHeaders.size() : "")
                    + "]";
        }
    }

    public record ResolvedAiRoute(
            AiScene scene,
            ResolvedAiTarget primary,
            ResolvedAiTarget fallback,
            boolean primaryInCooldown,
            boolean skipPrimaryToFallback
    ) {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProviderSummaryDto {
        private String id;
        private String name;
        private String protocol;
        private String baseUrl;
        private String apiKeyMasked;
        private boolean hasApiKey;
        private String defaultModel;
        private List<String> cachedModels;
        private String proxyMode;
        private String proxyUrl;
        private String reasoningEffort;
        private ProviderCapabilities capabilities;
        private Map<String, ModelMetaOverride> modelMetaOverrides;
        private Map<String, String> customHeaders;
        private Double inputPricePer1m;
        private Double outputPricePer1m;
        private String currency;
        private boolean primary;
        private boolean allowAsFallback;
        private boolean enabled;
        private int sortOrder;
        private int version;
        private String lastTestStatus;
        private String lastTestMessage;
        private Integer lastTestLatencyMs;
        private String lastTestedAt;
        private HealthSnapshot health;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SceneRouteDto {
        private String sceneKey;
        private String displayName;
        private String description;
        private String providerId;
        private String modelOverride;
        private String reasoningEffortOverride;
        private String fallbackMode;
        private String fallbackProviderId;
        private String fallbackModelOverride;
        private Integer maxTokensBudget;
        private String effectiveProviderId;
        private String effectiveProviderName;
        private String effectiveModel;
        private boolean configured;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProviderPresetDto {
        private String key;
        private String name;
        private String protocol;
        private String baseUrl;
        private String suggestedModel;
        private String proxyMode;
        private String currency;
        private Double inputPricePer1m;
        private Double outputPricePer1m;
        private ProviderCapabilities capabilities;
        private String hint;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SaveProviderRequest {
        private String id;
        private Integer version;
        private String name;
        private String protocol;
        private String baseUrl;
        private String apiKeyAction;
        private String apiKey;
        private String defaultModel;
        private List<String> cachedModels;
        private String proxyMode;
        private String proxyUrl;
        private String reasoningEffort;
        private ProviderCapabilities capabilities;
        private Map<String, ModelMetaOverride> modelMetaOverrides;
        private Map<String, String> customHeaders;
        private Double inputPricePer1m;
        private Double outputPricePer1m;
        private String currency;
        private Boolean primary;
        private Boolean allowAsFallback;
        private Boolean enabled;
        private Integer sortOrder;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ProviderProbeRequest {
        private String id;
        private String mode; // chat | web_search
        private String protocol;
        private String baseUrl;
        private String apiKeyAction;
        private String apiKey;
        private String model;
        private String proxyMode;
        private String proxyUrl;
        private String reasoningEffort;
        private Map<String, String> customHeaders;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SaveSceneRoutesRequest {
        private List<SceneRouteItemRequest> routes;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SceneRouteItemRequest {
        private String sceneKey;
        private String providerId;
        private String modelOverride;
        private String reasoningEffortOverride;
        private String fallbackMode;
        private String fallbackProviderId;
        private String fallbackModelOverride;
        private Integer maxTokensBudget;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ToggleProviderRequest {
        private Boolean enabled;
        private Boolean allowAsFallback;
        private Integer version;
    }

    public record UsageRecordEvent(
            AiScene scene,
            String providerId,
            String providerName,
            String modelName,
            int promptTokens,
            int completionTokens,
            int cachedTokens,
            int totalTokens,
            boolean usageKnown,
            Double inputPricePer1m,
            Double outputPricePer1m,
            boolean freeOrLocal,
            String currency,
            long elapsedMs,
            boolean success,
            boolean fallbackUsed,
            String errorCode,
            String sessionId
    ) {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UsageWindowDto {
        private long calls;
        private long successCalls;
        private double successRate;
        private long promptTokens;
        private long completionTokens;
        private long cachedTokens;
        private long totalTokens;
        private long fallbackCalls;
        private Map<String, Double> costByCurrency;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SceneUsageItemDto {
        private String sceneKey;
        private String displayName;
        private long calls;
        private long successCalls;
        private long totalTokens;
        private long cachedTokens;
        private Map<String, Double> costByCurrency;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProviderUsageItemDto {
        private String providerId;
        private String providerName;
        private long calls;
        private long successCalls;
        private long fallbackCalls;
        private long totalTokens;
        private long cachedTokens;
        private Map<String, Double> costByCurrency;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UsageSummaryDto {
        private int days;
        private long droppedCount;
        private UsageWindowDto today;
        private UsageWindowDto days7;
        private UsageWindowDto days30;
        private UsageWindowDto window;
        private List<SceneUsageItemDto> byScene;
        private List<ProviderUsageItemDto> byProvider;
    }
}
