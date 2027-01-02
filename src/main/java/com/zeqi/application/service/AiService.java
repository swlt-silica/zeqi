package com.zeqi.application.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.zeqi.application.ai.AiRoutingModels.*;
import com.zeqi.application.ai.service.AiProviderHealthTracker;
import com.zeqi.application.ai.service.AiRouteResolverService;
import com.zeqi.application.ai.service.AiTokenUsageService;
import com.zeqi.application.diagnostics.BrowserDiagnosticsService;
import com.zeqi.application.entity.AiEntity;
import com.zeqi.application.mapper.AiMapper;
import com.zeqi.application.scoring.service.ScoringWriteLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import javax.net.ssl.SSLHandshakeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * AI 服务（Spring 管理）
 * 兼容 OpenAI Chat Completions / Responses API、自建中转站（如 OneAPI / NewAPI）、
 * DeepSeek / 通义 / 硅基流动 / Ollama 等主流 OpenAI 兼容端点。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class AiService {
    public static final String CONFIG_KEY_REASONING_EFFORT = "AI_REASONING_EFFORT";
    private static final Set<String> SUPPORTED_REASONING_EFFORTS = Set.of("none", "minimal", "low", "medium", "high", "xhigh");
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;
    private static final int DEFAULT_DEEP_TIMEOUT_SECONDS = 120;
    public static final int LONG_TASK_TOTAL_TIMEOUT_SECONDS = 300;
    public static final int LONG_TASK_FIRST_TOKEN_TIMEOUT_SECONDS = 90;
    public static final int LONG_TASK_IDLE_TIMEOUT_SECONDS = 75;
    private static final Pattern LEADING_THINK_BLOCK = Pattern.compile("(?is)^<think>.*?</think>\\s*");
    private static final Pattern API_VERSION_SEGMENT_PATTERN = Pattern.compile("(?i)(?:^|/)v\\d+(?:[a-z0-9._-]*)?(?:/|$)");
    private static final Pattern CODE_FENCE_START = Pattern.compile("(?is)^\\s*```(?:json)?\\s*");
    private static final Pattern CODE_FENCE_END = Pattern.compile("(?is)\\s*```\\s*$");
    private static final Pattern ZHIPU_PARAM_ERROR_CODE_PATTERN = Pattern.compile("\"code\"\\s*:\\s*\"?(?:1210|1214)\"?");
    private static final Pattern SECRET_REDACT_PATTERN = Pattern.compile("(?i)(bearer\\s+\\S+|\\bsk-[a-z0-9_-]{8,}|(?:api[_-]?key|token|secret)\\s*[=:]\\s*[^\\s,;\"'}]+)");
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");

    private final ConfigService configService;
    private final AiMapper aiMapper;
    private volatile RawJsonTransport customRawJsonTransport = null;
    private volatile LongSupplier nanoClock = System::nanoTime;
    private volatile long longTaskTotalTimeoutMs = TimeUnit.SECONDS.toMillis(LONG_TASK_TOTAL_TIMEOUT_SECONDS);
    private volatile long longTaskFirstTokenTimeoutMs = TimeUnit.SECONDS.toMillis(LONG_TASK_FIRST_TOKEN_TIMEOUT_SECONDS);
    private volatile long longTaskIdleTimeoutMs = TimeUnit.SECONDS.toMillis(LONG_TASK_IDLE_TIMEOUT_SECONDS);

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private AiRouteResolverService routeResolverService;

    @Autowired(required = false)
    private AiProviderHealthTracker healthTracker;

    @Autowired(required = false)
    private AiTokenUsageService tokenUsageService;

    @Autowired(required = false)
    private BrowserDiagnosticsService diagnosticsService;

    /** 便于单元测试注入路由、健康冷却与账本协作者。 */
    public void setRoutingCollaboratorsForTesting(
            AiRouteResolverService routeResolverService,
            AiProviderHealthTracker healthTracker,
            AiTokenUsageService tokenUsageService
    ) {
        this.routeResolverService = routeResolverService;
        this.healthTracker = healthTracker;
        this.tokenUsageService = tokenUsageService;
    }

    /** 便于单元测试注入诊断服务（验证 OFF 模式禁产 AI 诊断事件与脱敏导出）。 */
    public void setDiagnosticsServiceForTesting(BrowserDiagnosticsService diagnosticsService) {
        this.diagnosticsService = diagnosticsService;
    }

    /** 便于单元测试缩短三层长任务超时预算，无需真实等待数分钟。 */
    public void setLongTaskTimeoutsForTesting(long totalMs, long firstTokenMs, long idleMs) {
        this.longTaskTotalTimeoutMs = Math.max(100L, totalMs);
        this.longTaskFirstTokenTimeoutMs = Math.max(50L, firstTokenMs);
        this.longTaskIdleTimeoutMs = Math.max(50L, idleMs);
    }

    /** 创建按任务隔离的请求取消作用域（供队列取消在途 HTTP / SSE 读取）。 */
    public static AiChatStreamClient.RequestCancelScope createCancelScope() {
        return new AiChatStreamClient.RequestCancelScope();
    }

    /**
     * 结构化 AI 调用异常：区分可兜底故障（429/402/502-504/超时/网络）与不可兜底错误（400/401/403/404/422/中断）。
     */
    public static class AiInvocationException extends RuntimeException {
        private final int httpStatus;
        private final String errorCode;
        private final boolean retryable;
        private final boolean quotaExhausted;
        private final String providerId;
        private final String modelName;
        private final int promptTokens;
        private final int completionTokens;
        private final int totalTokens;
        private final int cachedTokens;
        private final boolean usageKnown;

        public AiInvocationException(
                int httpStatus,
                String errorCode,
                boolean retryable,
                boolean quotaExhausted,
                String providerId,
                String modelName,
                String message,
                Throwable cause
        ) {
            this(httpStatus, errorCode, retryable, quotaExhausted, providerId, modelName, message, cause,
                    -1, -1, -1, 0, false);
        }

        public AiInvocationException(
                int httpStatus,
                String errorCode,
                boolean retryable,
                boolean quotaExhausted,
                String providerId,
                String modelName,
                String message,
                Throwable cause,
                int promptTokens,
                int completionTokens,
                int totalTokens,
                int cachedTokens,
                boolean usageKnown
        ) {
            super(message, cause);
            this.httpStatus = httpStatus;
            this.errorCode = errorCode;
            this.retryable = retryable;
            this.quotaExhausted = quotaExhausted;
            this.providerId = providerId;
            this.modelName = modelName;
            this.promptTokens = promptTokens;
            this.completionTokens = completionTokens;
            this.totalTokens = totalTokens;
            this.cachedTokens = cachedTokens;
            this.usageKnown = usageKnown;
        }

        public int getHttpStatus() { return httpStatus; }
        public String getErrorCode() { return errorCode; }
        public boolean isRetryable() { return retryable; }
        public boolean isQuotaExhausted() { return quotaExhausted; }
        public String getProviderId() { return providerId; }
        public String getModelName() { return modelName; }
        public int getPromptTokens() { return promptTokens; }
        public int getCompletionTokens() { return completionTokens; }
        public int getTotalTokens() { return totalTokens; }
        public int getCachedTokens() { return cachedTokens; }
        public boolean isUsageKnown() { return usageKnown; }
    }

    public enum NativeWebSearchDialect {
        OPENAI_RESPONSES,
        DASHSCOPE_NATIVE,
        ZHIPU_CHAT,
        HUNYUAN_CHAT,
        QIANFAN_CHAT,
        OPENROUTER_CHAT
    }

    public record RawJsonResponse(int statusCode, String body) {}

    @FunctionalInterface
    public interface RawJsonTransport {
        RawJsonResponse send(String endpoint, String apiKey, String overrideProxy, JSONObject payload, int timeoutSeconds) throws Exception;
    }

    /** 便于单元测试替换底层原生联网 HTTP 传输而不发起真实外网请求。 */
    public void setRawJsonTransportForTesting(RawJsonTransport transport) {
        this.customRawJsonTransport = transport;
    }

    /** 便于单元测试确定性验证超时预算扣减。 */
    public void setNanoClockForTesting(LongSupplier clock) {
        this.nanoClock = clock != null ? clock : System::nanoTime;
    }

    public record WebCitation(
            String title,
            String url,
            String snippet,
            String publishedDate,
            String sourceName
    ) {
        public WebCitation(String title, String url, String snippet) {
            this(title, url, snippet, "", "");
        }
    }

    public record NativeWebSearchFailure(
            NativeWebSearchDialect dialect,
            String endpoint,
            int httpStatus,
            String providerErrorCode,
            String providerErrorMessage,
            String failureKind
    ) {
        public static final String KIND_HTTP_ERROR = "HTTP_ERROR";
        public static final String KIND_NO_SEARCH_TRIGGERED = "NO_SEARCH_TRIGGERED";
        public static final String KIND_TIMEOUT = "TIMEOUT";
        public static final String KIND_NETWORK_ERROR = "NETWORK_ERROR";
        public static final String KIND_EMPTY_RESPONSE = "EMPTY_RESPONSE";
        public static final String KIND_PARSE_ERROR = "PARSE_ERROR";
        public static final String KIND_BUDGET_EXHAUSTED = "BUDGET_EXHAUSTED";
        public static final String KIND_INTERRUPTED = "INTERRUPTED";
        public static final String KIND_UNKNOWN = "UNKNOWN";

        public static NativeWebSearchFailure budgetExhausted(NativeWebSearchDialect dialect, String endpoint) {
            return new NativeWebSearchFailure(dialect, endpoint, -1, "", "", KIND_BUDGET_EXHAUSTED);
        }
    }

    private record DialectAttempt(AiChatResult result, NativeWebSearchFailure failure, String endpoint) {
        static DialectAttempt succeeded(AiChatResult result) {
            return new DialectAttempt(result, null, result != null ? result.endpointUsed() : "");
        }

        static DialectAttempt failed(NativeWebSearchFailure failure) {
            return new DialectAttempt(null, failure, failure != null ? failure.endpoint() : "");
        }
    }

    public record AiChatResult(
            String content,
            String modelUsed,
            String endpointUsed,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            long elapsedMs,
            String reasoningEffortApplied,
            boolean webSearchApplied,
            List<WebCitation> citations,
            NativeWebSearchFailure webSearchFailure,
            int cachedTokens
    ) {
        public AiChatResult(
                String content,
                String modelUsed,
                String endpointUsed,
                int promptTokens,
                int completionTokens,
                int totalTokens,
                long elapsedMs
        ) {
            this(content, modelUsed, endpointUsed, promptTokens, completionTokens, totalTokens, elapsedMs, null, false, List.of(), null, 0);
        }

        public AiChatResult(
                String content,
                String modelUsed,
                String endpointUsed,
                int promptTokens,
                int completionTokens,
                int totalTokens,
                long elapsedMs,
                String reasoningEffortApplied
        ) {
            this(content, modelUsed, endpointUsed, promptTokens, completionTokens, totalTokens, elapsedMs, reasoningEffortApplied, false, List.of(), null, 0);
        }

        public AiChatResult(
                String content,
                String modelUsed,
                String endpointUsed,
                int promptTokens,
                int completionTokens,
                int totalTokens,
                long elapsedMs,
                String reasoningEffortApplied,
                boolean webSearchApplied,
                List<WebCitation> citations
        ) {
            this(content, modelUsed, endpointUsed, promptTokens, completionTokens, totalTokens,
                    elapsedMs, reasoningEffortApplied, webSearchApplied, citations, null, 0);
        }

        public AiChatResult(
                String content,
                String modelUsed,
                String endpointUsed,
                int promptTokens,
                int completionTokens,
                int totalTokens,
                long elapsedMs,
                String reasoningEffortApplied,
                boolean webSearchApplied,
                List<WebCitation> citations,
                NativeWebSearchFailure webSearchFailure
        ) {
            this(content, modelUsed, endpointUsed, promptTokens, completionTokens, totalTokens,
                    elapsedMs, reasoningEffortApplied, webSearchApplied, citations, webSearchFailure, 0);
        }
    }

    /**
     * 发送 AI 请求（非流式）并返回回复内容（向后兼容旧打招呼调用）。
     */
    public String sendRequest(String content) {
        return sendRequest(AiScene.QUICK_ASSIST, content);
    }

    public String sendRequest(AiScene scene, String content) {
        return sendChatCompletion(scene, null, content, false, DEFAULT_TIMEOUT_SECONDS).content();
    }

    /**
     * 发送带模型原生联网搜索的请求（自动识别并适配 Responses API、阿里云百炼通义、智谱 GLM、
     * 腾讯混元、百度千帆、火山方舟豆包与 OpenRouter）；
     * 若当前网关或模型不支持返回可溯源网页引用的联网协议，自动返回 webSearchApplied=false 而不抛异常阻断主流程。
     */
    public AiChatResult sendWebSearchCompletion(
            String systemPrompt,
            String userPrompt,
            int timeoutSeconds
    ) {
        return sendWebSearchCompletion(AiScene.WEB_SEARCH, systemPrompt, userPrompt, timeoutSeconds);
    }

    public AiChatResult sendWebSearchCompletion(
            AiScene scene,
            String systemPrompt,
            String userPrompt,
            int timeoutSeconds
    ) {
        int effectiveTimeout = Math.max(15, timeoutSeconds > 0 ? timeoutSeconds : DEFAULT_TIMEOUT_SECONDS);
        ResolvedAiRoute route = resolveSceneRouteOrLegacy(scene != null ? scene : AiScene.WEB_SEARCH, "原生联网背调");
        return executeWebSearchWithSceneFallback(route, systemPrompt, userPrompt, effectiveTimeout);
    }

    public AiChatResult sendWebSearchCompletionWithConfig(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            int timeoutSeconds
    ) {
        return sendWebSearchCompletionWithDirective(
                baseUrl, apiKey, model, ProxyDirective.fromLegacyOverride(overrideProxy),
                reasoningEffort, systemPrompt, userPrompt, timeoutSeconds, null
        );
    }

    public AiChatResult sendWebSearchCompletionWithDirective(
            String baseUrl,
            String apiKey,
            String model,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            int timeoutSeconds,
            Long explicitDeadlineNanos
    ) {
        return sendWebSearchCompletionWithDirective(
                baseUrl, apiKey, model, proxyDirective, reasoningEffort,
                systemPrompt, userPrompt, timeoutSeconds, explicitDeadlineNanos, false
        );
    }

    public AiChatResult sendWebSearchCompletionWithDirective(
            String baseUrl,
            String apiKey,
            String model,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            int timeoutSeconds,
            Long explicitDeadlineNanos,
            boolean allowBlankKey
    ) {
        return sendWebSearchCompletionWithDirective(
                baseUrl, apiKey, model, proxyDirective, reasoningEffort,
                systemPrompt, userPrompt, timeoutSeconds, explicitDeadlineNanos, allowBlankKey, Map.of()
        );
    }

    public AiChatResult sendWebSearchCompletionWithDirective(
            String baseUrl,
            String apiKey,
            String model,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            int timeoutSeconds,
            Long explicitDeadlineNanos,
            boolean allowBlankKey,
            Map<String, String> customHeaders
    ) {
        boolean allowBlank = allowBlankKey || AiRouteResolverService.isBlankKeyAllowedByUrl(baseUrl);
        if (baseUrl == null || baseUrl.isBlank() || model == null || model.isBlank()
                || (!allowBlank && (apiKey == null || apiKey.isBlank()))) {
            throw new IllegalStateException("模型尚未配置（BASE_URL / API_KEY / MODEL），无法执行原生联网背调");
        }
        int effectiveTimeout = Math.max(15, timeoutSeconds > 0 ? timeoutSeconds : DEFAULT_TIMEOUT_SECONDS);
        String trimmedModel = model.trim();
        String trimmedKey = apiKey != null ? apiKey.trim() : "";
        String normalizedEffort = normalizeReasoningEffort(reasoningEffort);
        long startMs = System.currentTimeMillis();
        long deadlineNanos = explicitDeadlineNanos != null
                ? explicitDeadlineNanos
                : (nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(effectiveTimeout));
        String overrideProxyCompat = toLegacyProxyCompat(proxyDirective);

        List<NativeWebSearchDialect> plan = resolveNativeWebSearchPlan(baseUrl, trimmedModel);
        AiChatResult bestNoCitationResult = null;
        List<NativeWebSearchFailure> failures = new ArrayList<>();
        String lastEndpoint = buildResponsesEndpoint(baseUrl);

        for (NativeWebSearchDialect dialect : plan) {
            if (Thread.currentThread().isInterrupted()) {
                log.warn("模型原生联网线程已中断，停止尝试后续协议: model={}", trimmedModel);
                failures.add(new NativeWebSearchFailure(dialect, lastEndpoint, -1, "", "", NativeWebSearchFailure.KIND_INTERRUPTED));
                break;
            }
            if (remainingTimeoutSeconds(deadlineNanos, effectiveTimeout) <= 0) {
                log.warn("模型原生联网总超时预算已耗尽，停止尝试后续协议: dialect={}, model={}", dialect, trimmedModel);
                failures.add(NativeWebSearchFailure.budgetExhausted(dialect, lastEndpoint));
                break;
            }
            String dialectEndpoint = endpointForDialect(dialect, baseUrl);
            if (dialectEndpoint != null && !dialectEndpoint.isBlank()) {
                lastEndpoint = dialectEndpoint;
            }
            try {
                DialectAttempt attempt = executeNativeWebSearchDialect(
                        dialect, baseUrl, trimmedKey, trimmedModel, overrideProxyCompat, proxyDirective, normalizedEffort,
                        systemPrompt, userPrompt, effectiveTimeout, startMs, deadlineNanos, customHeaders
                );
                if (attempt != null && attempt.endpoint() != null && !attempt.endpoint().isBlank()) {
                    lastEndpoint = attempt.endpoint();
                }
                AiChatResult result = attempt != null ? attempt.result() : null;
                if (result != null && result.webSearchApplied()) {
                    if (!result.citations().isEmpty()) {
                        return result;
                    }
                    if (bestNoCitationResult == null) {
                        bestNoCitationResult = result;
                    }
                } else if (attempt != null && attempt.failure() != null) {
                    failures.add(attempt.failure());
                    if (isRetryableWebSearchFailure(attempt.failure())) {
                        log.warn("模型原生联网命中可重试故障(status={}, kind={})，立即早退交由外层单跳兜底: dialect={}, model={}",
                                attempt.failure().httpStatus(), attempt.failure().failureKind(), dialect, trimmedModel);
                        break;
                    }
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                log.warn("模型原生联网调用被中断，立即终止后续协议尝试: dialect={}, model={}", dialect, trimmedModel);
                failures.add(new NativeWebSearchFailure(dialect, lastEndpoint, -1, "", "", NativeWebSearchFailure.KIND_INTERRUPTED));
                break;
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("模型原生联网调用期间线程被中断，立即终止后续协议尝试: dialect={}, model={}", dialect, trimmedModel);
                    failures.add(new NativeWebSearchFailure(dialect, lastEndpoint, -1, "", "", NativeWebSearchFailure.KIND_INTERRUPTED));
                    break;
                }
                log.warn("模型原生联网协议调用异常 (dialect={}, model={}): {}", dialect, trimmedModel,
                        sanitizeDiagnosticText(e.getMessage(), trimmedKey, customHeaders, 200));
                NativeWebSearchFailure classified = classifyNativeSearchException(
                        dialect, lastEndpoint, trimmedKey, customHeaders, e);
                failures.add(classified);
                if (isRetryableWebSearchFailure(classified)) {
                    log.warn("模型原生联网命中可重试异常(status={}, kind={})，立即早退交由外层单跳兜底: dialect={}, model={}",
                            classified.httpStatus(), classified.failureKind(), dialect, trimmedModel);
                    break;
                }
            }
        }

        if (bestNoCitationResult != null) {
            return bestNoCitationResult;
        }
        NativeWebSearchFailure primaryFailure = selectPrimaryFailure(failures);
        String finalEndpoint = primaryFailure != null && primaryFailure.endpoint() != null && !primaryFailure.endpoint().isBlank()
                ? primaryFailure.endpoint()
                : lastEndpoint;
        return new AiChatResult("", trimmedModel, finalEndpoint, -1, -1, -1,
                Math.max(1L, System.currentTimeMillis() - startMs), null, false, List.of(), primaryFailure, 0);
    }

    /**
     * 按网关域名与模型家族规划原生联网搜索协议顺序：
     * 仅路由到可返回服务端结构化网页出处的单轮联网协议，避免触发扣费却无出处的兼容回退。
     */
    public static List<NativeWebSearchDialect> resolveNativeWebSearchPlan(String baseUrl, String model) {
        String host = extractHostLower(baseUrl);
        String modelTail = normalizeModelFamilyKey(model);
        List<NativeWebSearchDialect> plan = new ArrayList<>();

        if (isDashScopeStandardHost(host)) {
            plan.add(NativeWebSearchDialect.DASHSCOPE_NATIVE);
            plan.add(NativeWebSearchDialect.OPENAI_RESPONSES);
            return List.copyOf(plan);
        }
        if (host.endsWith(".maas.aliyuncs.com")) {
            plan.add(NativeWebSearchDialect.OPENAI_RESPONSES);
            plan.add(NativeWebSearchDialect.DASHSCOPE_NATIVE);
            return List.copyOf(plan);
        }
        if (isHostOrSubdomain(host, "bigmodel.cn") || isHostOrSubdomain(host, "z.ai")) {
            return List.of(NativeWebSearchDialect.ZHIPU_CHAT);
        }
        if (isHostOrSubdomain(host, "hunyuan.cloud.tencent.com")) {
            return List.of(NativeWebSearchDialect.HUNYUAN_CHAT);
        }
        if (host.equals("qianfan.baidubce.com") || host.endsWith(".baidubce.com")) {
            return List.of(NativeWebSearchDialect.QIANFAN_CHAT);
        }
        if (isHostOrSubdomain(host, "volces.com")) {
            return List.of(NativeWebSearchDialect.OPENAI_RESPONSES);
        }
        if (isHostOrSubdomain(host, "openrouter.ai")) {
            return List.of(NativeWebSearchDialect.OPENROUTER_CHAT, NativeWebSearchDialect.OPENAI_RESPONSES);
        }

        // OpenAI / Gemini / OneAPI / NewAPI / 自定义中转站：默认优先标准 Responses API；
        // 仅对明确能通过 Chat Completions 返回结构化网页出处的国产协议补充回退
        // （百炼标准 compatible-mode Chat Completions 默认不返回 search_info 来源，故不做盲目回退以避免白耗搜索额度）
        plan.add(NativeWebSearchDialect.OPENAI_RESPONSES);
        if (modelTail.startsWith("glm") || modelTail.startsWith("chatglm")) {
            plan.add(NativeWebSearchDialect.ZHIPU_CHAT);
        } else if (modelTail.startsWith("hunyuan")) {
            plan.add(NativeWebSearchDialect.HUNYUAN_CHAT);
        } else if (modelTail.startsWith("ernie")) {
            plan.add(NativeWebSearchDialect.QIANFAN_CHAT);
        }
        return List.copyOf(plan);
    }

    private int remainingTimeoutSeconds(long deadlineNanos, int maxSeconds) {
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - nanoClock.getAsLong());
        if (remainingMs < 1_000L) {
            return 0;
        }
        return (int) Math.min(maxSeconds, remainingMs / 1_000L);
    }

    private RawJsonResponse sendWithinDeadline(
            String endpoint,
            String apiKey,
            String overrideProxy,
            ProxyDirective proxyDirective,
            JSONObject payload,
            long deadlineNanos,
            int maxSeconds
    ) throws Exception {
        return sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, payload, deadlineNanos, maxSeconds, Map.of());
    }

    private RawJsonResponse sendWithinDeadline(
            String endpoint,
            String apiKey,
            String overrideProxy,
            ProxyDirective proxyDirective,
            JSONObject payload,
            long deadlineNanos,
            int maxSeconds,
            Map<String, String> customHeaders
    ) throws Exception {
        AiChatStreamClient.RequestCancelScope cancelScope = AiChatStreamClient.RequestCancelScope.current();
        if (cancelScope != null && cancelScope.isCancelled()) {
            throw new CancellationException("用户已取消");
        }
        if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("模型请求已中断");
        }
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - nanoClock.getAsLong());
        RawJsonTransport overrideTransport = this.customRawJsonTransport;
        if (overrideTransport != null) {
            if (remainingMs < 1_000L) {
                log.warn("模型请求剩余超时预算不足，跳过本次发送: endpoint={}", endpoint);
                return null;
            }
            long maxMs = TimeUnit.SECONDS.toMillis(Math.max(1, maxSeconds));
            long boundedMs = Math.min(maxMs, remainingMs);
            int remainingSec = (int) Math.min(maxSeconds, boundedMs / 1_000L);
            if (remainingSec <= 0) {
                log.warn("模型请求剩余超时预算不足，跳过本次发送: endpoint={}", endpoint);
                return null;
            }
            return overrideTransport.send(endpoint, apiKey, overrideProxy, payload, remainingSec);
        }
        if (remainingMs < 50L) {
            log.warn("模型请求剩余超时预算不足，跳过本次发送: endpoint={}", endpoint);
            return null;
        }
        long maxMs = TimeUnit.SECONDS.toMillis(Math.max(1, maxSeconds));
        long boundedMs = Math.min(maxMs, remainingMs);
        HttpResponse<String> resp = sendRawJsonWithDirectiveAndBudgetMs(endpoint, apiKey, proxyDirective, payload, boundedMs, customHeaders);
        return new RawJsonResponse(resp.statusCode(), resp.body());
    }

    private DialectAttempt executeNativeWebSearchDialect(
            NativeWebSearchDialect dialect,
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            int maxTimeoutSeconds,
            long startMs,
            long deadlineNanos,
            Map<String, String> customHeaders
    ) throws Exception {
        return switch (dialect) {
            case OPENAI_RESPONSES -> executeOpenAiResponsesWebSearch(
                    baseUrl, apiKey, model, overrideProxy, proxyDirective, reasoningEffort, systemPrompt, userPrompt, maxTimeoutSeconds, startMs, deadlineNanos, customHeaders);
            case DASHSCOPE_NATIVE -> executeDashScopeNativeWebSearch(
                    baseUrl, apiKey, model, overrideProxy, proxyDirective, systemPrompt, userPrompt, maxTimeoutSeconds, startMs, deadlineNanos, customHeaders);
            case ZHIPU_CHAT -> executeZhipuWebSearch(
                    baseUrl, apiKey, model, overrideProxy, proxyDirective, systemPrompt, userPrompt, maxTimeoutSeconds, startMs, deadlineNanos, customHeaders);
            case HUNYUAN_CHAT -> executeHunyuanWebSearch(
                    baseUrl, apiKey, model, overrideProxy, proxyDirective, systemPrompt, userPrompt, maxTimeoutSeconds, startMs, deadlineNanos, customHeaders);
            case QIANFAN_CHAT -> executeQianfanWebSearch(
                    baseUrl, apiKey, model, overrideProxy, proxyDirective, systemPrompt, userPrompt, maxTimeoutSeconds, startMs, deadlineNanos, customHeaders);
            case OPENROUTER_CHAT -> executeOpenRouterWebSearch(
                    baseUrl, apiKey, model, overrideProxy, proxyDirective, systemPrompt, userPrompt, maxTimeoutSeconds, startMs, deadlineNanos, customHeaders);
        };
    }

    private String endpointForDialect(NativeWebSearchDialect dialect, String baseUrl) {
        return switch (dialect) {
            case OPENAI_RESPONSES -> buildResponsesEndpoint(baseUrl);
            case DASHSCOPE_NATIVE -> buildDashScopeNativeEndpoint(baseUrl);
            case ZHIPU_CHAT, HUNYUAN_CHAT, QIANFAN_CHAT, OPENROUTER_CHAT -> buildChatCompletionsEndpoint(baseUrl);
        };
    }

    private DialectAttempt finalizeNativeSearchAttempt(
            NativeWebSearchDialect dialect,
            String endpoint,
            String apiKey,
            Map<String, String> customHeaders,
            RawJsonResponse resp,
            boolean isResponses,
            String model,
            long startMs,
            String appliedEffort,
            String logLabel
    ) {
        if (resp == null) {
            return DialectAttempt.failed(NativeWebSearchFailure.budgetExhausted(dialect, endpoint));
        }
        if (resp.statusCode() == 200) {
            AiChatResult parsed = parseSuccessResponse(resp.body(), endpoint, isResponses, model, startMs, appliedEffort, true);
            if (parsed.webSearchApplied()) {
                return DialectAttempt.succeeded(parsed);
            }
            return DialectAttempt.failed(new NativeWebSearchFailure(
                    dialect, endpoint, 200, "", "", NativeWebSearchFailure.KIND_NO_SEARCH_TRIGGERED));
        }
        log.warn("{}返回非 200 (status={}, endpoint={}): {}",
                logLabel, resp.statusCode(), endpoint, sanitizeDiagnosticText(resp.body(), apiKey, customHeaders, 320));
        return DialectAttempt.failed(buildHttpFailure(dialect, endpoint, apiKey, customHeaders, resp.statusCode(), resp.body()));
    }

    private DialectAttempt executeOpenAiResponsesWebSearch(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            int maxTimeoutSeconds,
            long startMs,
            long deadlineNanos,
            Map<String, String> customHeaders
    ) throws Exception {
        String endpoint = buildResponsesEndpoint(baseUrl);
        JSONObject payload = buildWebSearchResponsesPayload(model, systemPrompt, userPrompt, reasoningEffort);
        RawJsonResponse resp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, payload, deadlineNanos, maxTimeoutSeconds, customHeaders);
        if (resp == null) return DialectAttempt.failed(NativeWebSearchFailure.budgetExhausted(NativeWebSearchDialect.OPENAI_RESPONSES, endpoint));
        String appliedEffort = reasoningEffort;
        if ((resp.statusCode() == 400 || resp.statusCode() == 422) && reasoningEffort != null && isParameterCompatibilityError(resp.body())) {
            JSONObject plainPayload = buildWebSearchResponsesPayload(model, systemPrompt, userPrompt, null);
            RawJsonResponse retryResp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, plainPayload, deadlineNanos, maxTimeoutSeconds, customHeaders);
            if (retryResp != null) {
                resp = retryResp;
                appliedEffort = null;
            }
        }
        return finalizeNativeSearchAttempt(NativeWebSearchDialect.OPENAI_RESPONSES, endpoint, apiKey, customHeaders, resp,
                true, model, startMs, appliedEffort, "Responses 原生联网接口未启用或");
    }

    private DialectAttempt executeDashScopeNativeWebSearch(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            ProxyDirective proxyDirective,
            String systemPrompt,
            String userPrompt,
            int maxTimeoutSeconds,
            long startMs,
            long deadlineNanos,
            Map<String, String> customHeaders
    ) throws Exception {
        String endpoint = buildDashScopeNativeEndpoint(baseUrl);
        if (endpoint == null) {
            return DialectAttempt.failed(new NativeWebSearchFailure(
                    NativeWebSearchDialect.DASHSCOPE_NATIVE, "", -1, "", "无法构建百炼原生联网接口地址", NativeWebSearchFailure.KIND_UNKNOWN));
        }
        boolean disableThinking = isQwenThinkingSensitiveModel(model);
        JSONObject payload = buildDashScopeNativeWebSearchPayload(model, systemPrompt, userPrompt, true, disableThinking);
        RawJsonResponse resp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, payload, deadlineNanos, maxTimeoutSeconds, customHeaders);
        if (resp == null) return DialectAttempt.failed(NativeWebSearchFailure.budgetExhausted(NativeWebSearchDialect.DASHSCOPE_NATIVE, endpoint));
        if ((resp.statusCode() == 400 || resp.statusCode() == 422) && isDashScopeRetryableParamError(resp.body())) {
            boolean needDisableThinking = disableThinking || mentionsEnableThinkingError(resp.body());
            JSONObject retryPayload = buildDashScopeNativeWebSearchPayload(model, systemPrompt, userPrompt, false, needDisableThinking);
            RawJsonResponse retryResp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, retryPayload, deadlineNanos, maxTimeoutSeconds, customHeaders);
            if (retryResp != null) {
                resp = retryResp;
            }
        }
        return finalizeNativeSearchAttempt(NativeWebSearchDialect.DASHSCOPE_NATIVE, endpoint, apiKey, customHeaders, resp,
                false, model, startMs, null, "阿里云百炼原生联网接口");
    }

    private DialectAttempt executeZhipuWebSearch(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            ProxyDirective proxyDirective,
            String systemPrompt,
            String userPrompt,
            int maxTimeoutSeconds,
            long startMs,
            long deadlineNanos,
            Map<String, String> customHeaders
    ) throws Exception {
        String endpoint = buildChatCompletionsEndpoint(baseUrl);
        JSONObject payload = buildZhipuWebSearchPayload(model, systemPrompt, userPrompt, true);
        RawJsonResponse resp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, payload, deadlineNanos, maxTimeoutSeconds, customHeaders);
        if (resp == null) return DialectAttempt.failed(NativeWebSearchFailure.budgetExhausted(NativeWebSearchDialect.ZHIPU_CHAT, endpoint));
        if ((resp.statusCode() == 400 || resp.statusCode() == 422) && isZhipuRetryableSearchParamError(resp.body())) {
            JSONObject retryPayload = buildZhipuWebSearchPayload(model, systemPrompt, userPrompt, false);
            RawJsonResponse retryResp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, retryPayload, deadlineNanos, maxTimeoutSeconds, customHeaders);
            if (retryResp != null) {
                resp = retryResp;
            }
        }
        return finalizeNativeSearchAttempt(NativeWebSearchDialect.ZHIPU_CHAT, endpoint, apiKey, customHeaders, resp,
                false, model, startMs, null, "智谱 GLM 原生联网接口");
    }

    private DialectAttempt executeHunyuanWebSearch(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            ProxyDirective proxyDirective,
            String systemPrompt,
            String userPrompt,
            int maxTimeoutSeconds,
            long startMs,
            long deadlineNanos,
            Map<String, String> customHeaders
    ) throws Exception {
        String endpoint = buildChatCompletionsEndpoint(baseUrl);
        JSONObject payload = buildHunyuanWebSearchPayload(model, systemPrompt, userPrompt, true);
        RawJsonResponse resp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, payload, deadlineNanos, maxTimeoutSeconds, customHeaders);
        if (resp == null) return DialectAttempt.failed(NativeWebSearchFailure.budgetExhausted(NativeWebSearchDialect.HUNYUAN_CHAT, endpoint));
        if ((resp.statusCode() == 400 || resp.statusCode() == 422) && isParameterCompatibilityError(resp.body())) {
            JSONObject retryPayload = buildHunyuanWebSearchPayload(model, systemPrompt, userPrompt, false);
            RawJsonResponse retryResp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, retryPayload, deadlineNanos, maxTimeoutSeconds, customHeaders);
            if (retryResp != null) {
                resp = retryResp;
            }
        }
        return finalizeNativeSearchAttempt(NativeWebSearchDialect.HUNYUAN_CHAT, endpoint, apiKey, customHeaders, resp,
                false, model, startMs, null, "腾讯混元原生联网接口");
    }

    private DialectAttempt executeQianfanWebSearch(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            ProxyDirective proxyDirective,
            String systemPrompt,
            String userPrompt,
            int maxTimeoutSeconds,
            long startMs,
            long deadlineNanos,
            Map<String, String> customHeaders
    ) throws Exception {
        String endpoint = buildChatCompletionsEndpoint(baseUrl);
        JSONObject payload = buildQianfanWebSearchPayload(model, systemPrompt, userPrompt, true);
        RawJsonResponse resp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, payload, deadlineNanos, maxTimeoutSeconds, customHeaders);
        if (resp == null) return DialectAttempt.failed(NativeWebSearchFailure.budgetExhausted(NativeWebSearchDialect.QIANFAN_CHAT, endpoint));
        if ((resp.statusCode() == 400 || resp.statusCode() == 422) && isParameterCompatibilityError(resp.body())) {
            JSONObject retryPayload = buildQianfanWebSearchPayload(model, systemPrompt, userPrompt, false);
            RawJsonResponse retryResp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, retryPayload, deadlineNanos, maxTimeoutSeconds, customHeaders);
            if (retryResp != null) {
                resp = retryResp;
            }
        }
        return finalizeNativeSearchAttempt(NativeWebSearchDialect.QIANFAN_CHAT, endpoint, apiKey, customHeaders, resp,
                false, model, startMs, null, "百度千帆原生联网接口");
    }

    private DialectAttempt executeOpenRouterWebSearch(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            ProxyDirective proxyDirective,
            String systemPrompt,
            String userPrompt,
            int maxTimeoutSeconds,
            long startMs,
            long deadlineNanos,
            Map<String, String> customHeaders
    ) throws Exception {
        String endpoint = buildChatCompletionsEndpoint(baseUrl);
        JSONObject payload = buildOpenRouterWebSearchPayload(model, systemPrompt, userPrompt, false);
        RawJsonResponse resp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, payload, deadlineNanos, maxTimeoutSeconds, customHeaders);
        if (resp == null) return DialectAttempt.failed(NativeWebSearchFailure.budgetExhausted(NativeWebSearchDialect.OPENROUTER_CHAT, endpoint));
        if (resp.statusCode() == 400 || resp.statusCode() == 422) {
            JSONObject legacyPayload = buildOpenRouterWebSearchPayload(model, systemPrompt, userPrompt, true);
            RawJsonResponse retryResp = sendWithinDeadline(endpoint, apiKey, overrideProxy, proxyDirective, legacyPayload, deadlineNanos, maxTimeoutSeconds, customHeaders);
            if (retryResp != null) {
                resp = retryResp;
            }
        }
        return finalizeNativeSearchAttempt(NativeWebSearchDialect.OPENROUTER_CHAT, endpoint, apiKey, customHeaders, resp,
                false, model, startMs, null, "OpenRouter 原生联网接口");
    }

    private static boolean isZhipuRetryableSearchParamError(String body) {
        if (body == null) return false;
        return isParameterCompatibilityError(body) || body.toLowerCase(Locale.ROOT).contains("search_engine");
    }

    private static NativeWebSearchFailure buildHttpFailure(
            NativeWebSearchDialect dialect,
            String endpoint,
            String apiKey,
            Map<String, String> customHeaders,
            int statusCode,
            String rawBody
    ) {
        String errorCode = "";
        String errorMessage = "";
        if (rawBody != null && !rawBody.isBlank()) {
            String trimmed = rawBody.trim();
            if (trimmed.startsWith("{")) {
                try {
                    JSONObject root = new JSONObject(trimmed);
                    JSONObject errObj = root.optJSONObject("error");
                    if (errObj != null) {
                        errorCode = firstNonBlank(optScalarString(errObj, "code"), optScalarString(errObj, "type"));
                        errorMessage = firstNonBlank(optScalarString(errObj, "message"), optScalarString(errObj, "msg"));
                    } else if (root.opt("error") instanceof String errStr && !errStr.isBlank()) {
                        errorMessage = errStr;
                    }
                    if (errorCode == null || errorCode.isBlank()) {
                        errorCode = firstNonBlank(optScalarString(root, "code"), optScalarString(root, "error_code"));
                    }
                    if (errorMessage == null || errorMessage.isBlank()) {
                        errorMessage = firstNonBlank(
                                optScalarString(root, "message"),
                                firstNonBlank(optScalarString(root, "error_msg"),
                                        firstNonBlank(optScalarString(root, "msg"), optScalarString(root, "detail")))
                        );
                    }
                } catch (Exception ignore) {
                    errorMessage = trimmed;
                }
            } else {
                errorMessage = trimmed;
            }
        }
        return new NativeWebSearchFailure(
                dialect,
                endpoint != null ? endpoint : "",
                statusCode,
                sanitizeDiagnosticText(errorCode, apiKey, customHeaders, 40),
                sanitizeDiagnosticText(errorMessage, apiKey, customHeaders, 160),
                NativeWebSearchFailure.KIND_HTTP_ERROR
        );
    }

    private static NativeWebSearchFailure classifyNativeSearchException(
            NativeWebSearchDialect dialect,
            String endpoint,
            String apiKey,
            Map<String, String> customHeaders,
            Exception e
    ) {
        String kind;
        String msg = e != null ? e.getMessage() : "";
        if (hasCauseOfType(e, HttpTimeoutException.class, SocketTimeoutException.class, TimeoutException.class)) {
            kind = NativeWebSearchFailure.KIND_TIMEOUT;
        } else if (hasCauseOfType(e, UnknownHostException.class, ConnectException.class, NoRouteToHostException.class,
                SSLHandshakeException.class, IOException.class)) {
            kind = NativeWebSearchFailure.KIND_NETWORK_ERROR;
        } else if (msg != null && msg.contains("AI 返回内容为空")) {
            kind = NativeWebSearchFailure.KIND_EMPTY_RESPONSE;
        } else if (e instanceof org.json.JSONException) {
            kind = NativeWebSearchFailure.KIND_PARSE_ERROR;
        } else {
            kind = NativeWebSearchFailure.KIND_UNKNOWN;
        }
        return new NativeWebSearchFailure(
                dialect,
                endpoint != null ? endpoint : "",
                -1,
                "",
                sanitizeDiagnosticText(msg, apiKey, customHeaders, 160),
                kind
        );
    }

    private static NativeWebSearchFailure selectPrimaryFailure(List<NativeWebSearchFailure> failures) {
        if (failures == null || failures.isEmpty()) return null;
        NativeWebSearchFailure best = null;
        int bestScore = Integer.MIN_VALUE;
        for (NativeWebSearchFailure candidate : failures) {
            if (candidate == null) continue;
            int score = failurePriority(candidate);
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private static int failurePriority(NativeWebSearchFailure f) {
        if (f == null) return Integer.MIN_VALUE;
        if (NativeWebSearchFailure.KIND_HTTP_ERROR.equals(f.failureKind())) {
            int status = f.httpStatus();
            if (status == 401 || status == 402 || status == 403 || status == 429) return 100;
            if (status == 400 || status == 422) return 80;
            if (status >= 500 && status != 501) return 70;
            if (status == 404 || status == 405 || status == 501) return 20;
            return 60;
        }
        return switch (f.failureKind()) {
            case NativeWebSearchFailure.KIND_NO_SEARCH_TRIGGERED -> 90;
            case NativeWebSearchFailure.KIND_EMPTY_RESPONSE -> 85;
            case NativeWebSearchFailure.KIND_TIMEOUT -> 65;
            case NativeWebSearchFailure.KIND_NETWORK_ERROR -> 60;
            case NativeWebSearchFailure.KIND_PARSE_ERROR, NativeWebSearchFailure.KIND_UNKNOWN -> 50;
            case NativeWebSearchFailure.KIND_BUDGET_EXHAUSTED, NativeWebSearchFailure.KIND_INTERRUPTED -> 10;
            default -> 40;
        };
    }

    private static String optScalarString(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null;
        Object val = obj.opt(key);
        if (val instanceof String s) {
            return s.isBlank() ? null : s.trim();
        }
        if (val instanceof Number || val instanceof Boolean) {
            return String.valueOf(val);
        }
        return null;
    }

    private static final Pattern SENSITIVE_CUSTOM_HEADER_NAME = Pattern.compile(
            "(?i)(token|key|secret|auth|session|cookie|pass|sig|cred)");

    private static String sanitizeDiagnosticText(String raw, String apiKey, int maxLen) {
        return sanitizeDiagnosticText(raw, apiKey, Map.of(), maxLen);
    }

    public static String sanitizeDiagnosticText(String raw, String apiKey, Map<String, String> customHeaders, int maxLen) {
        if (raw == null || raw.isBlank()) return "";
        String cleaned = raw.trim();
        if (cleaned.startsWith("<")) {
            cleaned = HTML_TAG_PATTERN.matcher(cleaned).replaceAll(" ");
        }
        if (apiKey != null && apiKey.trim().length() >= 6) {
            cleaned = cleaned.replace(apiKey.trim(), "[已隐藏密钥]");
        }
        if (customHeaders != null && !customHeaders.isEmpty()) {
            List<String> sensitiveValues = new ArrayList<>();
            for (Map.Entry<String, String> entry : customHeaders.entrySet()) {
                String k = entry.getKey() == null ? "" : entry.getKey().trim();
                String v = entry.getValue() == null ? "" : entry.getValue().trim();
                if (v.isEmpty()) continue;
                boolean sensitiveName = SENSITIVE_CUSTOM_HEADER_NAME.matcher(k).find();
                boolean longOpaqueValue = v.length() >= 16 && !v.startsWith("http://") && !v.startsWith("https://");
                if ((sensitiveName && v.length() >= 4) || longOpaqueValue) {
                    sensitiveValues.add(v);
                    if (sensitiveName) {
                        String lowerVal = v.toLowerCase(Locale.ROOT);
                        if (lowerVal.startsWith("bearer ") && v.length() >= 11) {
                            String bare = v.substring(7).trim();
                            if (bare.length() >= 4) sensitiveValues.add(bare);
                        } else if (lowerVal.startsWith("basic ") && v.length() >= 10) {
                            String bare = v.substring(6).trim();
                            if (bare.length() >= 4) sensitiveValues.add(bare);
                        }
                    }
                }
            }
            sensitiveValues.sort(Comparator.comparingInt(String::length).reversed());
            for (String secret : sensitiveValues) {
                cleaned = cleaned.replace(secret, "[已隐藏自定义头]");
            }
        }
        cleaned = SECRET_REDACT_PATTERN.matcher(cleaned).replaceAll("[已隐藏密钥]");
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        return truncate(cleaned, maxLen);
    }

    @SafeVarargs
    private static boolean hasCauseOfType(Throwable t, Class<? extends Throwable>... types) {
        Throwable cursor = t;
        int depth = 0;
        while (cursor != null && depth++ < 8) {
            for (Class<? extends Throwable> type : types) {
                if (type.isInstance(cursor)) return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    public static JSONObject buildWebSearchResponsesPayload(
            String model,
            String systemPrompt,
            String userPrompt,
            String reasoningEffort
    ) {
        JSONObject req = buildRequestPayload(model, systemPrompt, userPrompt, true, false, false, reasoningEffort);
        JSONArray tools = new JSONArray();
        JSONObject ws = new JSONObject();
        ws.put("type", "web_search");
        tools.put(ws);
        req.put("tools", tools);
        return req;
    }

    public static String buildDashScopeNativeEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.isBlank()) return null;
        try {
            URI uri = URI.create(normalized);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) return null;
            int port = uri.getPort();
            String origin = port >= 0 ? (scheme + "://" + host + ":" + port) : (scheme + "://" + host);
            return origin + "/api/v1/services/aigc/text-generation/generation";
        } catch (Exception e) {
            return null;
        }
    }

    public static JSONObject buildDashScopeNativeWebSearchPayload(
            String model,
            String systemPrompt,
            String userPrompt,
            boolean forcedSearch,
            boolean disableThinking
    ) {
        JSONObject req = new JSONObject();
        req.put("model", model);
        JSONObject input = new JSONObject();
        input.put("messages", buildChatMessages(systemPrompt, userPrompt));
        req.put("input", input);

        JSONObject parameters = new JSONObject();
        parameters.put("result_format", "message");
        parameters.put("enable_search", true);
        JSONObject searchOptions = new JSONObject();
        searchOptions.put("enable_source", true);
        if (forcedSearch) {
            searchOptions.put("forced_search", true);
        }
        parameters.put("search_options", searchOptions);
        if (disableThinking) {
            parameters.put("enable_thinking", false);
        }
        req.put("parameters", parameters);
        return req;
    }

    public static JSONObject buildZhipuWebSearchPayload(
            String model,
            String systemPrompt,
            String userPrompt,
            boolean includeSearchEngine
    ) {
        JSONObject req = buildRequestPayload(model, systemPrompt, userPrompt, false, false, false, null);
        JSONObject wsCfg = new JSONObject();
        wsCfg.put("enable", true);
        wsCfg.put("search_result", true);
        if (includeSearchEngine) {
            wsCfg.put("search_engine", "search_std");
        }
        JSONObject tool = new JSONObject();
        tool.put("type", "web_search");
        tool.put("web_search", wsCfg);
        req.put("tools", new JSONArray().put(tool));
        return req;
    }

    public static JSONObject buildHunyuanWebSearchPayload(
            String model,
            String systemPrompt,
            String userPrompt,
            boolean forceSearch
    ) {
        JSONObject req = buildRequestPayload(model, systemPrompt, userPrompt, false, false, false, null);
        req.put("enable_enhancement", true);
        req.put("search_info", true);
        req.put("citation", true);
        if (forceSearch) {
            req.put("force_search_enhancement", true);
        }
        return req;
    }

    public static JSONObject buildQianfanWebSearchPayload(
            String model,
            String systemPrompt,
            String userPrompt,
            boolean includeTrace
    ) {
        JSONObject req = buildRequestPayload(model, systemPrompt, userPrompt, false, false, false, null);
        JSONObject ws = new JSONObject();
        ws.put("enable", true);
        ws.put("enable_citation", true);
        if (includeTrace) {
            ws.put("enable_trace", true);
        }
        req.put("web_search", ws);
        return req;
    }

    public static JSONObject buildOpenRouterWebSearchPayload(
            String model,
            String systemPrompt,
            String userPrompt,
            boolean useLegacyPlugin
    ) {
        JSONObject req = buildRequestPayload(model, systemPrompt, userPrompt, false, false, false, null);
        if (useLegacyPlugin) {
            JSONObject plugin = new JSONObject();
            plugin.put("id", "web");
            plugin.put("max_results", 5);
            req.put("plugins", new JSONArray().put(plugin));
        } else {
            JSONObject tool = new JSONObject();
            tool.put("type", "openrouter:web_search");
            req.put("tools", new JSONArray().put(tool));
        }
        return req;
    }

    private static JSONArray buildChatMessages(String systemPrompt, String userPrompt) {
        JSONArray messages = new JSONArray();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", systemPrompt);
            messages.put(sys);
        }
        JSONObject usr = new JSONObject();
        usr.put("role", "user");
        usr.put("content", userPrompt != null ? userPrompt : "");
        messages.put(usr);
        return messages;
    }

    private static String extractHostLower(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.isBlank()) return "";
        try {
            String host = URI.create(normalized).getHost();
            return host != null ? host.trim().toLowerCase(Locale.ROOT) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean isDashScopeStandardHost(String host) {
        return host.equals("dashscope.aliyuncs.com")
                || host.equals("dashscope-intl.aliyuncs.com")
                || host.equals("dashscope-us.aliyuncs.com");
    }

    private static boolean isHostOrSubdomain(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    private static String normalizeModelFamilyKey(String model) {
        if (model == null || model.isBlank()) return "";
        String lower = model.trim().toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < lower.length()) {
            lower = lower.substring(slash + 1);
        }
        return lower;
    }

    private static boolean isQwenThinkingSensitiveModel(String model) {
        String m = normalizeModelFamilyKey(model);
        return m.startsWith("qwen3") && !m.contains("instruct");
    }

    private static boolean mentionsEnableThinkingError(String body) {
        if (body == null) return false;
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("enable_thinking") || lower.contains("non-streaming");
    }

    private static boolean isDashScopeRetryableParamError(String body) {
        return mentionsEnableThinkingError(body) || isParameterCompatibilityError(body)
                || (body != null && body.toLowerCase(Locale.ROOT).contains("search_options"))
                || (body != null && body.toLowerCase(Locale.ROOT).contains("forced_search"));
    }

    private HttpResponse<String> sendRawJson(
            String endpoint,
            String apiKey,
            String overrideProxy,
            JSONObject payload,
            int timeoutSeconds
    ) throws Exception {
        return sendRawJsonWithBudgetMs(endpoint, apiKey, overrideProxy, payload,
                TimeUnit.SECONDS.toMillis(Math.max(1, timeoutSeconds)));
    }

    /**
     * 使用 sendAsync + 总截止时间等待完整响应（含响应头与响应正文），到期立即取消底层请求。
     */
    HttpResponse<String> sendRawJsonWithBudgetMs(
            String endpoint,
            String apiKey,
            String overrideProxy,
            JSONObject payload,
            long timeoutMillis
    ) throws Exception {
        return sendRawJsonWithDirectiveAndBudgetMs(endpoint, apiKey, ProxyDirective.fromLegacyOverride(overrideProxy), payload, timeoutMillis);
    }

    HttpResponse<String> sendRawJsonWithDirectiveAndBudgetMs(
            String endpoint,
            String apiKey,
            ProxyDirective proxyDirective,
            JSONObject payload,
            long timeoutMillis
    ) throws Exception {
        return sendRawJsonWithDirectiveAndBudgetMs(endpoint, apiKey, proxyDirective, payload, timeoutMillis, Map.of());
    }

    HttpResponse<String> sendRawJsonWithDirectiveAndBudgetMs(
            String endpoint,
            String apiKey,
            ProxyDirective proxyDirective,
            JSONObject payload,
            long timeoutMillis,
            Map<String, String> customHeaders
    ) throws Exception {
        AiChatStreamClient.RequestCancelScope cancelScope = AiChatStreamClient.RequestCancelScope.current();
        if (cancelScope != null && cancelScope.isCancelled()) {
            throw new CancellationException("用户已取消");
        }
        if (cancelScope != null && cancelScope.isShutdownAborted()) {
            throw new InterruptedException("服务正在关闭");
        }
        long effectiveMs = Math.max(1L, timeoutMillis);
        URI uri = URI.create(endpoint);
        int connectSec = (int) Math.max(1L, Math.min(30L, (effectiveMs + 999L) / 1_000L));
        HttpClient client = buildHttpClient(uri, proxyDirective, connectSec);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMillis(effectiveMs))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        applyAuthHeaders(reqBuilder, apiKey);
        applyCustomHeaders(reqBuilder, customHeaders);
        HttpRequest request = reqBuilder
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();
        CompletableFuture<HttpResponse<String>> future =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        Runnable abortAction = () -> future.cancel(true);
        if (cancelScope != null) {
            cancelScope.registerAbort(abortAction);
        }
        try {
            return future.get(effectiveMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            future.cancel(true);
            throw new HttpTimeoutException("AI 请求超时（含响应正文超过 " + effectiveMs + "ms）");
        } catch (CancellationException ce) {
            future.cancel(true);
            if (cancelScope != null && cancelScope.isShutdownAborted() && !cancelScope.isCancelled()) {
                throw new InterruptedException("服务正在关闭");
            }
            throw ce;
        } catch (InterruptedException ie) {
            future.cancel(true);
            if (cancelScope != null && cancelScope.isCancelled()) {
                throw new CancellationException("用户已取消");
            }
            if (cancelScope == null || !cancelScope.isShutdownAborted()) {
                Thread.currentThread().interrupt();
            }
            throw ie;
        } catch (ExecutionException ee) {
            if (cancelScope != null && cancelScope.isCancelled()) {
                throw new CancellationException("用户已取消");
            }
            if (cancelScope != null && cancelScope.isShutdownAborted()) {
                throw new InterruptedException("服务正在关闭");
            }
            Throwable cause = ee.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw new RuntimeException(cause != null ? cause : ee);
        } finally {
            if (cancelScope != null) {
                cancelScope.clearAbort(abortAction);
            }
        }
    }

    /**
     * 发送系统+用户双角色结构化请求（向后兼容旧无场景调用，默认归口 QUICK_ASSIST）。
     */
    public AiChatResult sendChatCompletion(
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSeconds
    ) {
        return sendChatCompletion(AiScene.QUICK_ASSIST, systemPrompt, userPrompt, expectJson, timeoutSeconds);
    }

    public record ToolCall(String id, String name, String argumentsJson) {}

    public record ToolChatResult(
            String content,
            List<ToolCall> toolCalls,
            String modelUsed,
            String endpointUsed,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            int cachedTokens,
            long elapsedMs,
            boolean toolCallsUnsupported
    ) {}

    /**
     * M4 参谋专用多轮工具调用补全：复用 T-31 场景路由、代理指令、Ollama 免 Key、流式取消与用量记账。
     * 当底层网关明确不支持 tools/tool_choice 时返回 toolCallsUnsupported=true，供上层平滑降级至 JSON 计划档。
     */
    public ToolChatResult sendToolChatCompletion(
            AiScene scene,
            List<JSONObject> messages,
            JSONArray tools,
            boolean expectJson,
            int timeoutSeconds,
            java.util.function.Consumer<String> onContentDelta
    ) {
        AiScene effectiveScene = scene != null ? scene : AiScene.AGENT_CHAT;
        int effectiveTimeout = Math.max(15, timeoutSeconds > 0 ? timeoutSeconds : 90);
        ResolvedAiRoute route = resolveSceneRouteOrLegacy(effectiveScene, "择栖参谋对话");
        ResolvedAiTarget primary = route.primary();
        ResolvedAiTarget fallback = route.fallback();
        boolean hasFallback = fallback != null;

        long totalBudgetMs = TimeUnit.SECONDS.toMillis(effectiveTimeout);
        long totalDeadlineNanos = nanoClock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(totalBudgetMs);

        if (route.skipPrimaryToFallback() && hasFallback) {
            return invokeAndTrackToolChat(effectiveScene, fallback, messages, tools, expectJson, effectiveTimeout, totalDeadlineNanos, true, onContentDelta);
        }
        try {
            return invokeAndTrackToolChat(effectiveScene, primary, messages, tools, expectJson, effectiveTimeout, totalDeadlineNanos, false, onContentDelta);
        } catch (AiInvocationException firstErr) {
            AiChatStreamClient.RequestCancelScope scope = AiChatStreamClient.RequestCancelScope.current();
            if (!hasFallback || !firstErr.isRetryable()
                    || (scope != null && (scope.isCancelled() || scope.isShutdownAborted()))
                    || Thread.currentThread().isInterrupted()) {
                throw firstErr;
            }
            int remainingSec = remainingTimeoutSeconds(totalDeadlineNanos, effectiveTimeout);
            if (remainingSec < 8) throw firstErr;
            log.warn("场景 {} 主模型 {} 工具对话失败({})，切换备用模型 {}", effectiveScene, primary.providerId(), firstErr.getErrorCode(), fallback.providerId());
            return invokeAndTrackToolChat(effectiveScene, fallback, messages, tools, expectJson, remainingSec, totalDeadlineNanos, true, onContentDelta);
        }
    }

    private ToolChatResult invokeAndTrackToolChat(
            AiScene scene,
            ResolvedAiTarget target,
            List<JSONObject> messages,
            JSONArray tools,
            boolean expectJson,
            int timeoutSec,
            long deadlineNanos,
            boolean fallbackUsed,
            java.util.function.Consumer<String> onContentDelta
    ) {
        long startMs = System.currentTimeMillis();
        String endpoint = buildChatCompletionsEndpoint(target.baseUrl());
        String apiKey = target.apiKey() != null ? target.apiKey().trim() : "";
        String model = target.model().trim();
        boolean allowBlankKey = target.allowsBlankKey() || AiRouteResolverService.isBlankKeyAllowedByUrl(target.baseUrl());
        if (apiKey.isEmpty() && !allowBlankKey) {
            throw new IllegalStateException("缺少必要配置: API_KEY");
        }
        boolean includeTools = tools != null && !tools.isEmpty();
        // 兼容仅支持 /v1/responses 协议的端点/模型（如 Codex 中转）：带 tools 直接交由 Tier 2/3 降级，纯文本直接复用已支持 Responses API 的链路
        if (shouldPreferResponsesEndpoint(target.baseUrl(), model)) {
            if (includeTools) {
                log.info("模型 {} 优先走 Responses API，跳过 /chat/completions tool_calls 交由参谋自动降级", model);
                return new ToolChatResult("", List.of(), model, buildResponsesEndpoint(target.baseUrl()), -1, -1, -1, 0,
                        Math.max(1L, System.currentTimeMillis() - startMs), true);
            }
            return delegateToolChatToStandardChat(scene, target, messages, expectJson, timeoutSec, deadlineNanos, fallbackUsed, onContentDelta);
        }
        boolean useStream = shouldUseStreamingForTarget(target);
        boolean includeStreamOptions = useStream;
        boolean includeTemperature = !isRestrictedParameterModel(model);
        boolean includeResponseFormat = expectJson && !includeTools && !isRestrictedParameterModel(model);
        String currentEffort = normalizeReasoningEffort(target.reasoningEffort());

        try {
            HttpClient client = buildHttpClient(URI.create(endpoint), target.proxyDirective(), Math.max(10, timeoutSec));
            for (int attempt = 0; attempt < 4; attempt++) {
                JSONObject payload = new JSONObject();
                payload.put("model", model);
                JSONArray msgArr = new JSONArray();
                if (messages != null) {
                    for (JSONObject m : messages) if (m != null) msgArr.put(m);
                }
                payload.put("messages", msgArr);
                if (includeTools) {
                    payload.put("tools", tools);
                    payload.put("tool_choice", "auto");
                }
                if (includeTemperature) {
                    payload.put("temperature", includeTools || expectJson ? 0.2 : 0.4);
                }
                if (includeResponseFormat) {
                    payload.put("response_format", new JSONObject().put("type", "json_object"));
                }
                if (currentEffort != null) {
                    payload.put("reasoning_effort", currentEffort);
                }
                if (useStream) {
                    payload.put("stream", true);
                    if (includeStreamOptions) {
                        payload.put("stream_options", new JSONObject().put("include_usage", true));
                    }
                }

                long firstTokenMs = Math.min(TimeUnit.SECONDS.toMillis(Math.max(15, timeoutSec)), 60_000L);
                long idleMs = 45_000L;
                AiChatStreamClient.StreamExecutionOutcome outcome = AiChatStreamClient.execute(
                        client, endpoint, apiKey, target.customHeaders(), payload, deadlineNanos,
                        firstTokenMs, idleMs, nanoClock, AiChatStreamClient.RequestCancelScope.current(),
                        useStream ? onContentDelta : null
                );

                if (outcome.kind() == AiChatStreamClient.OutcomeKind.STREAM_SUCCESS) {
                    List<ToolCall> calls = outcome.toolCalls().stream()
                            .map(tc -> new ToolCall(tc.id(), tc.name(), tc.arguments())).toList();
                    String resolvedModel = firstNonBlank(outcome.modelUsed(), model);
                    AiChatResult usageCarrier = new AiChatResult(outcome.content(), resolvedModel, endpoint,
                            outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                            outcome.elapsedMs(), currentEffort, false, List.of(), null, outcome.cachedTokens());
                    recordHealthSuccess(target.providerId());
                    recordUsageSuccess(scene, target, usageCarrier, fallbackUsed);
                    return new ToolChatResult(outcome.content(), calls, resolvedModel, endpoint,
                            outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                            outcome.cachedTokens(), outcome.elapsedMs(), false);
                }
                if (outcome.kind() == AiChatStreamClient.OutcomeKind.INPLACE_JSON_SUCCESS) {
                    ToolChatResult parsed = parseInPlaceToolJson(outcome.rawBody(), endpoint, model, startMs);
                    if (onContentDelta != null && parsed.toolCalls().isEmpty() && !parsed.content().isBlank()) {
                        try { onContentDelta.accept(parsed.content()); } catch (Exception ignore) {}
                    }
                    AiChatResult usageCarrier = new AiChatResult(parsed.content(), parsed.modelUsed(), endpoint,
                            parsed.promptTokens(), parsed.completionTokens(), parsed.totalTokens(),
                            parsed.elapsedMs(), currentEffort, false, List.of(), null, parsed.cachedTokens());
                    recordHealthSuccess(target.providerId());
                    recordUsageSuccess(scene, target, usageCarrier, fallbackUsed);
                    return parsed;
                }
                if (outcome.kind() == AiChatStreamClient.OutcomeKind.CANCELLED) {
                    throw new AiInvocationException(-1, "CANCELLED", false, false, target.providerId(), model, "用户已取消", outcome.cause());
                }
                if (outcome.kind() == AiChatStreamClient.OutcomeKind.HTTP_ERROR) {
                    int st = outcome.httpStatus();
                    String errBody = outcome.rawBody() != null ? outcome.rawBody() : "";
                    if (shouldTryFallbackEndpoint(st, errBody)) {
                        if (includeTools) {
                            log.info("端点 {} 返回 HTTP {}（仅支持 Responses 或不支持 chat/completions 工具调用），交由参谋自动降级", endpoint, st);
                            return new ToolChatResult("", List.of(), model, endpoint, -1, -1, -1, 0,
                                    Math.max(1L, System.currentTimeMillis() - startMs), true);
                        }
                        return delegateToolChatToStandardChat(scene, target, messages, expectJson, timeoutSec, deadlineNanos, fallbackUsed, onContentDelta);
                    }
                    if ((st == 400 || st == 422 || st == 501) && includeTools && isToolCallingUnsupportedError(errBody)) {
                        log.info("模型 {} 端点暂不支持原生 tool_calls，交由参谋运行时自动降级至 JSON 计划模式", model);
                        return new ToolChatResult("", List.of(), model, endpoint, -1, -1, -1, 0,
                                Math.max(1L, System.currentTimeMillis() - startMs), true);
                    }
                    if ((st == 400 || st == 422) && useStream && includeStreamOptions && isStreamOptionsError(errBody)) {
                        includeStreamOptions = false;
                        continue;
                    }
                    if ((st == 400 || st == 422) && useStream && isStreamingUnsupportedError(errBody)) {
                        useStream = false;
                        includeStreamOptions = false;
                        continue;
                    }
                    if ((st == 400 || st == 422) && currentEffort != null && isReasoningEffortError(errBody)) {
                        currentEffort = null;
                        continue;
                    }
                    if ((st == 400 || st == 422) && includeResponseFormat && isResponseFormatError(errBody)) {
                        includeResponseFormat = false;
                        continue;
                    }
                    if ((st == 400 || st == 422) && includeTemperature && isTemperatureError(errBody)) {
                        includeTemperature = false;
                        continue;
                    }
                    AiInvocationException httpEx = buildHttpInvocationException(st, errBody, apiKey, target.customHeaders(), target.providerId(), model, "参谋对话请求失败");
                    recordHealthFailure(target.providerId(), httpEx.isQuotaExhausted(), httpEx.isRetryable(), httpEx.getErrorCode());
                    recordUsageFailure(scene, target, Math.max(1L, System.currentTimeMillis() - startMs), fallbackUsed, httpEx);
                    throw httpEx;
                }
                AiInvocationException err = new AiInvocationException(
                        outcome.httpStatus(), outcome.kind().name(), !outcome.receivedMeaningfulDelta(), false,
                        target.providerId(), model,
                        firstNonBlank(sanitizeDiagnosticText(outcome.errorMessage(), apiKey, target.customHeaders(), 200), "参谋请求失败"),
                        outcome.cause(), outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                        outcome.cachedTokens(), outcome.usageKnown()
                );
                if (!"CANCELLED".equals(err.getErrorCode()) && !"INTERRUPTED".equals(err.getErrorCode())) {
                    recordHealthFailure(target.providerId(), err.isQuotaExhausted(), err.isRetryable(), err.getErrorCode());
                }
                recordUsageFailure(scene, target, Math.max(1L, System.currentTimeMillis() - startMs), fallbackUsed, err);
                throw err;
            }
            throw new AiInvocationException(-1, "COMPAT_EXHAUSTED", false, false, target.providerId(), model, "参谋模型参数兼容重试已耗尽", null);
        } catch (AiInvocationException | IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            AiInvocationException ex = classifyExceptionToInvocation(e, apiKey, target.customHeaders(), target.providerId(), model, "参谋对话调用失败");
            recordHealthFailure(target.providerId(), ex.isQuotaExhausted(), ex.isRetryable(), ex.getErrorCode());
            recordUsageFailure(scene, target, Math.max(1L, System.currentTimeMillis() - startMs), fallbackUsed, ex);
            throw ex;
        }
    }

    private ToolChatResult delegateToolChatToStandardChat(
            AiScene scene,
            ResolvedAiTarget target,
            List<JSONObject> messages,
            boolean expectJson,
            int timeoutSec,
            long deadlineNanos,
            boolean fallbackUsed,
            java.util.function.Consumer<String> onContentDelta
    ) {
        StringBuilder sys = new StringBuilder();
        StringBuilder user = new StringBuilder();
        if (messages != null) {
            for (JSONObject m : messages) {
                if (m == null) continue;
                String role = m.optString("role", "user");
                String content = m.optString("content", "");
                if (content.isBlank()) continue;
                if ("system".equals(role)) {
                    if (!sys.isEmpty()) sys.append("\n\n");
                    sys.append(content);
                } else {
                    if (!user.isEmpty()) user.append("\n\n");
                    if ("assistant".equals(role)) user.append("[上一轮回复]\n");
                    user.append(content);
                }
            }
        }
        AiChatResult res = invokeAndTrackChat(scene, target, sys.toString(), user.toString(), expectJson, timeoutSec, deadlineNanos, fallbackUsed);
        if (onContentDelta != null && res.content() != null && !res.content().isBlank()) {
            try { onContentDelta.accept(res.content()); } catch (Exception ignore) {}
        }
        return new ToolChatResult(
                res.content() != null ? res.content() : "",
                List.of(),
                res.modelUsed(),
                res.endpointUsed(),
                res.promptTokens(),
                res.completionTokens(),
                res.totalTokens(),
                res.cachedTokens(),
                res.elapsedMs(),
                false
        );
    }

    private static boolean isToolCallingUnsupportedError(String errBody) {
        if (errBody == null || errBody.isBlank()) return false;
        String lower = errBody.toLowerCase(Locale.ROOT);
        return (lower.contains("tool") || lower.contains("function"))
                && (lower.contains("not support") || lower.contains("unsupported") || lower.contains("does not support")
                    || lower.contains("unknown field") || lower.contains("invalid parameter") || lower.contains("unrecognized"));
    }

    private static ToolChatResult parseInPlaceToolJson(String body, String endpoint, String fallbackModel, long startMs) {
        JSONObject root = new JSONObject(body);
        String resolvedModel = firstNonBlank(root.optString("model", ""), fallbackModel);
        int promptTokens = -1, completionTokens = -1, totalTokens = -1, cachedTokens = 0;
        JSONObject usage = root.optJSONObject("usage");
        if (usage != null) {
            promptTokens = usage.optInt("prompt_tokens", usage.optInt("input_tokens", -1));
            completionTokens = usage.optInt("completion_tokens", usage.optInt("output_tokens", -1));
            totalTokens = usage.optInt("total_tokens", -1);
            if (totalTokens < 0 && promptTokens >= 0 && completionTokens >= 0) totalTokens = promptTokens + completionTokens;
            cachedTokens = extractCachedTokens(usage);
        }
        String content = "";
        List<ToolCall> calls = new ArrayList<>();
        JSONArray choices = root.optJSONArray("choices");
        if (choices != null && !choices.isEmpty()) {
            JSONObject msg = choices.optJSONObject(0) != null ? choices.optJSONObject(0).optJSONObject("message") : null;
            if (msg != null) {
                content = stripThinkingBlocks(msg.optString("content", ""));
                JSONArray tcArr = msg.optJSONArray("tool_calls");
                if (tcArr != null) {
                    for (int i = 0; i < tcArr.length(); i++) {
                        JSONObject tc = tcArr.optJSONObject(i);
                        if (tc == null) continue;
                        JSONObject fn = tc.optJSONObject("function");
                        if (fn == null) continue;
                        String name = fn.optString("name", "").trim();
                        if (name.isEmpty()) continue;
                        String id = firstNonBlank(tc.optString("id", ""), "call_" + i);
                        String args = fn.optString("arguments", "{}");
                        calls.add(new ToolCall(id, name, args.isBlank() ? "{}" : args));
                    }
                }
            }
        }
        return new ToolChatResult(content, List.copyOf(calls), resolvedModel, endpoint,
                promptTokens, completionTokens, totalTokens, cachedTokens,
                Math.max(1L, System.currentTimeMillis() - startMs), false);
    }

    /**
     * 按语义场景路由执行对话补全：统一 deadlineNanos、健康冷却跳过、单跳安全兜底与逐次落账。
     */
    public AiChatResult sendChatCompletion(
            AiScene scene,
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSeconds
    ) {
        AiScene effectiveScene = scene != null ? scene : AiScene.QUICK_ASSIST;
        int effectiveTimeout = Math.max(10, timeoutSeconds > 0 ? timeoutSeconds : DEFAULT_DEEP_TIMEOUT_SECONDS);
        ResolvedAiRoute route = resolveSceneRouteOrLegacy(effectiveScene, "AI 对话调用");
        return executeChatWithSceneFallback(route, systemPrompt, userPrompt, expectJson, effectiveTimeout);
    }

    /**
     * 长任务专用对话补全（深度研判 / 面试攻略 / 简历微调与成稿 / 复盘洞察与多 Offer 对比）：
     * - 对 `/chat/completions` 启用后端内部 SSE 流式聚合（兼容返回 HTTP 200 普通 JSON 原地解析）；
     * - 三层超时（首有效 Token 90s / 生成期间空闲 75s / 主备及兼容重试共享 300s 总预算）；
     * - 吐出首个有效思考或正文后断流严禁自动兜底或进入 JSON 修复，防止重复扣费。
     */
    public AiChatResult sendLongChatCompletion(
            AiScene scene,
            String systemPrompt,
            String userPrompt,
            boolean expectJson
    ) {
        AiScene effectiveScene = scene != null ? scene : AiScene.DEEP_ANALYSIS;
        ResolvedAiRoute route = resolveSceneRouteOrLegacy(effectiveScene, "AI 长任务调用");
        return executeLongChatWithSceneFallback(route, systemPrompt, userPrompt, expectJson);
    }

    /**
     * 发送多模态识图请求（向后兼容旧无场景调用，默认归口 VISION_EXTRACT）。
     */
    public AiChatResult sendVisionCompletion(
            String systemPrompt,
            String userPrompt,
            List<String> imageDataUrls,
            int timeoutSeconds
    ) {
        return sendVisionCompletion(AiScene.VISION_EXTRACT, systemPrompt, userPrompt, imageDataUrls, timeoutSeconds);
    }

    public AiChatResult sendVisionCompletion(
            AiScene scene,
            String systemPrompt,
            String userPrompt,
            List<String> imageDataUrls,
            int timeoutSeconds
    ) {
        if (imageDataUrls == null || imageDataUrls.isEmpty()) {
            throw new IllegalArgumentException("请至少提供一张需要识别的图片");
        }
        AiScene effectiveScene = scene != null ? scene : AiScene.VISION_EXTRACT;
        int effectiveTimeout = Math.max(20, timeoutSeconds > 0 ? timeoutSeconds : 90);
        ResolvedAiRoute route = resolveSceneRouteOrLegacy(effectiveScene, "AI 识图");
        return executeVisionWithSceneFallback(route, systemPrompt, userPrompt, imageDataUrls, effectiveTimeout);
    }

    AiChatResult sendVisionCompletionWithTarget(
            ResolvedAiTarget target,
            String systemPrompt,
            String userPrompt,
            List<String> imageDataUrls,
            int timeoutSeconds,
            long deadlineNanos
    ) {
        String baseUrl = target.baseUrl();
        String apiKey = target.apiKey() != null ? target.apiKey().trim() : "";
        String model = target.model().trim();
        boolean preferResponses = shouldPreferResponsesEndpoint(baseUrl, model);
        String primaryEndpoint = preferResponses
                ? buildResponsesEndpoint(baseUrl)
                : buildChatCompletionsEndpoint(baseUrl);
        String fallbackEndpoint = preferResponses
                ? buildChatCompletionsEndpoint(baseUrl)
                : buildResponsesEndpoint(baseUrl);
        long startMs = System.currentTimeMillis();
        String proxyCompat = toLegacyProxyCompat(target.proxyDirective());

        try {
            JSONObject primaryPayload = buildVisionPayload(model, systemPrompt, userPrompt, imageDataUrls, preferResponses);
            RawJsonResponse resp = sendWithinDeadline(primaryEndpoint, apiKey, proxyCompat, target.proxyDirective(), primaryPayload, deadlineNanos, timeoutSeconds, target.customHeaders());
            if (resp == null) {
                throw new AiInvocationException(-1, "TIMEOUT", true, false, target.providerId(), model,
                        "AI 识图请求超时（预算耗尽）", null);
            }
            if (resp.statusCode() == 200) {
                return parseSuccessResponse(resp.body(), primaryEndpoint, preferResponses, model, startMs, null);
            }

            int status = resp.statusCode();
            String errBody = resp.body();
            if (isRetryableHttpStatus(status)) {
                throw buildHttpInvocationException(status, errBody, apiKey, target.customHeaders(), target.providerId(), model, "AI 识图请求失败");
            }

            if (!primaryEndpoint.equals(fallbackEndpoint) && shouldTryFallbackEndpoint(status, errBody)) {
                boolean fbResponses = isResponsesEndpoint(fallbackEndpoint);
                JSONObject fbPayload = buildVisionPayload(model, systemPrompt, userPrompt, imageDataUrls, fbResponses);
                RawJsonResponse fbResp = sendWithinDeadline(fallbackEndpoint, apiKey, proxyCompat, target.proxyDirective(), fbPayload, deadlineNanos, timeoutSeconds, target.customHeaders());
                if (fbResp == null) {
                    throw new AiInvocationException(-1, "TIMEOUT", true, false, target.providerId(), model,
                            "AI 识图请求超时（预算耗尽）", null);
                }
                if (fbResp.statusCode() == 200) {
                    return parseSuccessResponse(fbResp.body(), fallbackEndpoint, fbResponses, model, startMs, null);
                }
                status = fbResp.statusCode();
                errBody = fbResp.body();
                if (isRetryableHttpStatus(status)) {
                    throw buildHttpInvocationException(status, errBody, apiKey, target.customHeaders(), target.providerId(), model, "AI 识图请求失败");
                }
            }

            String lower = errBody != null ? errBody.toLowerCase(Locale.ROOT) : "";
            if (status == 400 || status == 415 || status == 422
                    || lower.contains("image") || lower.contains("vision") || lower.contains("multimodal")) {
                throw new IllegalStateException("当前模型（" + model
                        + "）暂不支持识图。截图仍可正常本地存档，如需自动识图请切换多模态模型（如 GPT-4o / Gemini / Claude / Qwen-VL）。");
            }
            throw buildHttpInvocationException(status, errBody, apiKey, target.customHeaders(), target.providerId(), model, "AI 识图请求失败");
        } catch (AiInvocationException | IllegalStateException | IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("AI 识图调用异常 (model={}): {}", model,
                    sanitizeDiagnosticText(e.getMessage(), apiKey, target.customHeaders(), 200));
            throw classifyExceptionToInvocation(e, apiKey, target.customHeaders(), target.providerId(), model, "AI 识图调用失败");
        }
    }

    public static JSONObject buildVisionPayload(
            String model,
            String systemPrompt,
            String userPrompt,
            List<String> imageDataUrls,
            boolean useResponsesFormat
    ) {
        JSONObject req = new JSONObject();
        req.put("model", model);
        if (useResponsesFormat) {
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                req.put("instructions", systemPrompt);
            }
            JSONArray content = new JSONArray();
            content.put(new JSONObject().put("type", "input_text").put("text", userPrompt != null ? userPrompt : ""));
            for (String url : imageDataUrls) {
                if (url != null && !url.isBlank()) {
                    content.put(new JSONObject().put("type", "input_image").put("image_url", url));
                }
            }
            JSONArray input = new JSONArray();
            input.put(new JSONObject().put("role", "user").put("content", content));
            req.put("input", input);
        } else {
            JSONArray messages = new JSONArray();
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                messages.put(new JSONObject().put("role", "system").put("content", systemPrompt));
            }
            JSONArray content = new JSONArray();
            content.put(new JSONObject().put("type", "text").put("text", userPrompt != null ? userPrompt : ""));
            for (String url : imageDataUrls) {
                if (url != null && !url.isBlank()) {
                    content.put(new JSONObject()
                            .put("type", "image_url")
                            .put("image_url", new JSONObject().put("url", url)));
                }
            }
            messages.put(new JSONObject().put("role", "user").put("content", content));
            req.put("messages", messages);
        }
        return req;
    }

    /**
     * 从配置的 OpenAI 兼容网关（OpenAI / DeepSeek / OneAPI / NewAPI / Ollama）拉取可用模型列表。
     */
    public Map<String, Object> fetchAvailableModels(
            String overrideBaseUrl,
            String overrideApiKey,
            String overrideProxy
    ) {
        Map<String, Object> resp = new LinkedHashMap<>();
        GatewayConfig gateway;
        try {
            gateway = resolveGateway(overrideBaseUrl, overrideApiKey, null);
        } catch (IllegalArgumentException e) {
            resp.put("success", false);
            resp.put("message", e.getMessage());
            return resp;
        }
        AiProtocol proto = AiRouteResolverService.isBlankKeyAllowedByUrl(gateway.baseUrl()) && gateway.apiKey().isBlank()
                ? AiProtocol.OLLAMA : AiProtocol.OPENAI_COMPAT;
        ResolvedAiTarget target = new ResolvedAiTarget(
                "legacy", "legacy", proto, gateway.baseUrl(), gateway.apiKey(), "",
                ProxyDirective.fromLegacyOverride(overrideProxy), null,
                ProviderCapabilities.empty(), null, null, "CNY"
        );
        return fetchAvailableModels(target);
    }

    public Map<String, Object> fetchAvailableModels(ResolvedAiTarget target) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String endpoint = buildModelsEndpoint(target.baseUrl());
        long startMs = System.currentTimeMillis();
        try {
            URI uri = URI.create(endpoint);
            HttpClient client = buildHttpClient(uri, target.proxyDirective(), 20);
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json");
            applyAuthHeaders(reqBuilder, target.apiKey());
            applyCustomHeaders(reqBuilder, target.customHeaders());
            HttpResponse<String> httpResp = client.send(reqBuilder.GET().build(), HttpResponse.BodyHandlers.ofString());

            // Ollama 部分部署未启用 /v1/models 时自动回退 /api/tags
            if (httpResp.statusCode() == 404 && target.protocol() == AiProtocol.OLLAMA) {
                String ollamaTags = buildOllamaTagsEndpoint(target.baseUrl());
                if (ollamaTags != null && !ollamaTags.equals(endpoint)) {
                    URI tagsUri = URI.create(ollamaTags);
                    HttpRequest.Builder tagsReq = HttpRequest.newBuilder()
                            .uri(tagsUri)
                            .timeout(Duration.ofSeconds(20))
                            .header("Accept", "application/json");
                    applyAuthHeaders(tagsReq, target.apiKey());
                    applyCustomHeaders(tagsReq, target.customHeaders());
                    HttpResponse<String> tagsResp = client.send(tagsReq.GET().build(), HttpResponse.BodyHandlers.ofString());
                    if (tagsResp.statusCode() == 200) {
                        endpoint = ollamaTags;
                        httpResp = tagsResp;
                    }
                }
            }

            long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
            if (httpResp.statusCode() != 200) {
                resp.put("success", false);
                resp.put("endpointUsed", endpoint);
                resp.put("message", String.format("获取模型列表失败（HTTP %d）：%s",
                        httpResp.statusCode(), sanitizeDiagnosticText(httpResp.body(), target.apiKey(), target.customHeaders(), 200)));
                return resp;
            }

            List<Map<String, String>> models = parseModelsResponse(httpResp.body());
            resp.put("success", true);
            resp.put("models", models);
            resp.put("count", models.size());
            resp.put("endpointUsed", endpoint);
            resp.put("elapsedMs", elapsedMs);
            resp.put("message", models.isEmpty()
                    ? "接口连接成功，但网关未返回模型列表（你仍可手动输入模型名）"
                    : String.format("成功获取 %d 个可用模型（耗时 %dms）", models.size(), elapsedMs));
            return resp;
        } catch (Exception e) {
            log.warn("拉取可用模型列表异常 (endpoint={}): {}", endpoint, sanitizeDiagnosticText(e.getMessage(), target.apiKey(), target.customHeaders(), 200));
            resp.put("success", false);
            resp.put("endpointUsed", endpoint);
            resp.put("message", "获取模型列表失败：" + sanitizeDiagnosticText(e.getMessage(), target.apiKey(), target.customHeaders(), 200));
            return resp;
        }
    }

    /**
     * 测试 LLM 连通性（支持前端传入未保存的表单覆盖值与思考强度，也支持留空读取已保存配置）。
     */
    public Map<String, Object> testConnection(
            String overrideBaseUrl,
            String overrideApiKey,
            String overrideModel,
            String overrideProxy
    ) {
        return testConnection(overrideBaseUrl, overrideApiKey, overrideModel, overrideProxy, null);
    }

    public Map<String, Object> testConnection(
            String overrideBaseUrl,
            String overrideApiKey,
            String overrideModel,
            String overrideProxy,
            String overrideReasoningEffort
    ) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String effort = overrideReasoningEffort != null
                ? overrideReasoningEffort
                : configService.getConfigValue(CONFIG_KEY_REASONING_EFFORT);
        String requestedEffort = normalizeReasoningEffort(effort);

        GatewayConfig gateway;
        try {
            gateway = resolveGateway(overrideBaseUrl, overrideApiKey, overrideModel);
        } catch (IllegalArgumentException e) {
            resp.put("success", false);
            resp.put("message", e.getMessage());
            return resp;
        }
        String model = gateway.model();
        if (model == null || model.isBlank()) {
            resp.put("success", false);
            resp.put("message", "请先填写 AI 模型名称");
            return resp;
        }
        AiProtocol proto = AiRouteResolverService.isBlankKeyAllowedByUrl(gateway.baseUrl()) && gateway.apiKey().isBlank()
                ? AiProtocol.OLLAMA : AiProtocol.OPENAI_COMPAT;
        ResolvedAiTarget target = new ResolvedAiTarget(
                "legacy", "legacy", proto, gateway.baseUrl(), gateway.apiKey(), model,
                ProxyDirective.fromLegacyOverride(overrideProxy), requestedEffort,
                ProviderCapabilities.empty(), null, null, "CNY"
        );
        return testTargetConnection(target);
    }

    public Map<String, Object> testTargetConnection(ResolvedAiTarget target) {
        Map<String, Object> resp = new LinkedHashMap<>();
        String requestedEffort = normalizeReasoningEffort(target.reasoningEffort());
        try {
            long deadlineNanos = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(30);
            AiChatResult result = sendChatCompletionWithDirective(
                    target.baseUrl(),
                    target.apiKey(),
                    target.model(),
                    target.proxyDirective(),
                    requestedEffort,
                    "You are a concise connectivity probe. Reply with valid JSON only.",
                    "请仅回复 JSON: {\"ok\":true,\"reply\":\"pong\"}",
                    true,
                    30,
                    deadlineNanos,
                    target.allowsBlankKey() || AiRouteResolverService.isBlankKeyAllowedByUrl(target.baseUrl()),
                    target.providerId(),
                    target.customHeaders()
            );
            String resolvedModel = firstNonBlank(result.modelUsed(), target.model());
            String effortHint = "";
            if (requestedEffort != null) {
                effortHint = result.reasoningEffortApplied() != null
                        ? "，推理强度：" + result.reasoningEffortApplied()
                        : "（该模型未接受推理强度参数，已自动兼容降级）";
            }
            resp.put("success", true);
            resp.put("modelUsed", resolvedModel);
            resp.put("endpointUsed", result.endpointUsed());
            resp.put("elapsedMs", result.elapsedMs());
            resp.put("totalTokens", result.totalTokens());
            resp.put("reasoningEffortApplied", result.reasoningEffortApplied());
            resp.put("message", String.format(
                    "LLM 连接成功！模型：%s，耗时 %dms（端点：%s）%s",
                    resolvedModel,
                    result.elapsedMs(),
                    shortEndpointMode(result.endpointUsed()),
                    effortHint
            ));
            return resp;
        } catch (Exception e) {
            resp.put("success", false);
            resp.put("message", "LLM 连接失败：" + sanitizeDiagnosticText(e.getMessage(), target.apiKey(), target.customHeaders(), 220));
            return resp;
        }
    }

    public AiChatResult sendChatCompletionWithConfig(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSeconds
    ) {
        return sendChatCompletionWithConfig(
                baseUrl, apiKey, model, overrideProxy, null,
                systemPrompt, userPrompt, expectJson, timeoutSeconds
        );
    }

    /**
     * 使用指定配置发送聊天补全请求，支持：
     * 1. 本地/内网地址自动绕过 AI_PROXY（确保本机兼容网关 / Ollama 127.0.0.1 直连不撞外网代理）；
     * 2. 自动兼容 Chat Completions 与 Responses API，并在端点/参数 400/404 时自愈回退；
     * 3. 兼容推理模型思考强度参数（reasoning.effort / reasoning_effort），非推理模型遇到 400 自动剥离降级。
     */
    public AiChatResult sendChatCompletionWithConfig(
            String baseUrl,
            String apiKey,
            String model,
            String overrideProxy,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSeconds
    ) {
        int effectiveTimeout = Math.max(10, timeoutSeconds);
        long deadlineNanos = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(effectiveTimeout);
        return sendChatCompletionWithDirective(
                baseUrl,
                apiKey,
                model,
                ProxyDirective.fromLegacyOverride(overrideProxy),
                reasoningEffort,
                systemPrompt,
                userPrompt,
                expectJson,
                effectiveTimeout,
                deadlineNanos,
                AiRouteResolverService.isBlankKeyAllowedByUrl(baseUrl),
                "direct",
                Map.of()
        );
    }

    private AiChatResult sendChatCompletionWithDirective(
            String baseUrl,
            String apiKey,
            String model,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSeconds,
            long deadlineNanos,
            boolean allowBlankKey,
            String providerId,
            Map<String, String> customHeaders
    ) {
        return sendChatCompletionInternal(
                null, baseUrl, apiKey, model, proxyDirective, reasoningEffort,
                systemPrompt, userPrompt, expectJson, timeoutSeconds, deadlineNanos,
                allowBlankKey, providerId, customHeaders, false, false, 0L, 0L
        );
    }

    private AiChatResult sendChatCompletionInternal(
            AiScene scene,
            String baseUrl,
            String apiKey,
            String model,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSeconds,
            long deadlineNanos,
            boolean allowBlankKey,
            String providerId,
            Map<String, String> customHeaders,
            boolean fallbackUsed,
            boolean preferStreaming,
            long firstTokenTimeoutMs,
            long idleTimeoutMs
    ) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("缺少必要配置: BASE_URL");
        }
        String trimmedKey = apiKey != null ? apiKey.trim() : "";
        if (trimmedKey.isEmpty() && !allowBlankKey) {
            throw new IllegalStateException("缺少必要配置: API_KEY");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalStateException("缺少必要配置: MODEL");
        }

        int effectiveTimeout = Math.max(5, timeoutSeconds);
        String normalizedEffort = normalizeReasoningEffort(reasoningEffort);
        boolean preferResponses = shouldPreferResponsesEndpoint(baseUrl, model);
        String primaryEndpoint = preferResponses
                ? buildResponsesEndpoint(baseUrl)
                : buildChatCompletionsEndpoint(baseUrl);
        String fallbackEndpoint = preferResponses
                ? buildChatCompletionsEndpoint(baseUrl)
                : buildResponsesEndpoint(baseUrl);

        boolean allowTemperature = !isRestrictedParameterModel(model);
        boolean allowResponseFormat = expectJson && !preferResponses && !isRestrictedParameterModel(model);
        boolean canStreamPrimary = preferStreaming && !preferResponses && this.customRawJsonTransport == null;

        long startMs = System.currentTimeMillis();
        try {
            return executeWithFallbacks(
                    scene,
                    primaryEndpoint,
                    fallbackEndpoint,
                    trimmedKey,
                    model.trim(),
                    proxyDirective,
                    normalizedEffort,
                    systemPrompt,
                    userPrompt,
                    allowTemperature,
                    allowResponseFormat,
                    effectiveTimeout,
                    startMs,
                    deadlineNanos,
                    providerId,
                    customHeaders,
                    fallbackUsed,
                    canStreamPrimary,
                    firstTokenTimeoutMs,
                    idleTimeoutMs
            );
        } catch (AiInvocationException e) {
            throw e;
        } catch (Exception e) {
            log.error("调用 AI 服务异常 (model={}, endpoint={}): {}", model, primaryEndpoint,
                    sanitizeDiagnosticText(e.getMessage(), trimmedKey, customHeaders, 240));
            AiInvocationException classified = classifyExceptionToInvocation(e, trimmedKey, customHeaders, providerId, model.trim(), "AI请求失败");
            recordChatDiagnostics(scene, primaryEndpoint, canStreamPrimary, classified.getHttpStatus(),
                    -1L, -1L, 0, Math.max(1L, System.currentTimeMillis() - startMs), "", false,
                    fallbackUsed, AiInvocationDiagnostics.CompatFallback.NONE, normalizedEffort,
                    classified.getErrorCode(), classified.getErrorCode());
            throw classified;
        }
    }

    private AiChatResult executeWithFallbacks(
            AiScene scene,
            String primaryEndpoint,
            String fallbackEndpoint,
            String apiKey,
            String model,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            boolean allowTemperature,
            boolean allowResponseFormat,
            int timeoutSeconds,
            long startMs,
            long deadlineNanos,
            String providerId,
            Map<String, String> customHeaders,
            boolean fallbackUsed,
            boolean preferStreaming,
            long firstTokenTimeoutMs,
            long idleTimeoutMs
    ) throws Exception {
        String endpoint = primaryEndpoint;
        boolean isResponses = isResponsesEndpoint(endpoint);
        boolean useStream = preferStreaming && !isResponses;
        boolean includeStreamOptions = useStream;
        boolean includeTemperature = allowTemperature;
        boolean includeResponseFormat = allowResponseFormat && !isResponses;
        String currentEffort = reasoningEffort;
        boolean triedEffortMinimal = false;
        boolean switchedEndpoint = false;
        AiInvocationDiagnostics.CompatFallback compatFallback = AiInvocationDiagnostics.CompatFallback.NONE;

        final int maxCompatAttempts = 5;
        int status = -1;
        String errBody = "";

        for (int attempt = 0; attempt < maxCompatAttempts; attempt++) {
            AiChatStreamClient.RequestCancelScope cancelScope = AiChatStreamClient.RequestCancelScope.current();
            if (cancelScope != null && cancelScope.isCancelled()) {
                long elapsed = Math.max(1L, System.currentTimeMillis() - startMs);
                recordChatDiagnostics(scene, endpoint, useStream, -1, -1L, -1L, 0, elapsed, "",
                        false, fallbackUsed, compatFallback, currentEffort, "CANCELLED", "CANCELLED");
                throw new AiInvocationException(-1, "CANCELLED", false, false, providerId, model, "用户已取消", null);
            }
            if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
                long elapsed = Math.max(1L, System.currentTimeMillis() - startMs);
                recordChatDiagnostics(scene, endpoint, useStream, -1, -1L, -1L, 0, elapsed, "",
                        false, fallbackUsed, compatFallback, currentEffort, "INTERRUPTED", "INTERRUPTED");
                throw new AiInvocationException(-1, "INTERRUPTED", false, false, providerId, model, "AI请求失败：请求已中断", null);
            }

            if (useStream) {
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - nanoClock.getAsLong());
                if (remainingMs <= 0L) {
                    long elapsed = Math.max(1L, System.currentTimeMillis() - startMs);
                    recordChatDiagnostics(scene, endpoint, true, -1, -1L, -1L, 0, elapsed, "",
                            false, fallbackUsed, compatFallback, currentEffort, "TIMEOUT_TOTAL", "TIMEOUT_TOTAL");
                    throw new AiInvocationException(-1, "TIMEOUT_TOTAL", false, false, providerId, model,
                            "AI 请求超时（剩余预算不足）", null);
                }
                JSONObject streamPayload = buildRequestPayload(
                        model, systemPrompt, userPrompt, false,
                        includeTemperature, includeResponseFormat, currentEffort
                );
                streamPayload.put("stream", true);
                if (includeStreamOptions) {
                    streamPayload.put("stream_options", new JSONObject().put("include_usage", true));
                }
                URI uri = URI.create(endpoint);
                int connectSec = (int) Math.max(1L, Math.min(30L, (remainingMs + 999L) / 1_000L));
                HttpClient client = buildHttpClient(uri, proxyDirective, connectSec);
                AiChatStreamClient.StreamExecutionOutcome outcome = AiChatStreamClient.execute(
                        client, endpoint, apiKey, customHeaders, streamPayload,
                        deadlineNanos, firstTokenTimeoutMs, idleTimeoutMs, nanoClock, cancelScope
                );

                switch (outcome.kind()) {
                    case STREAM_SUCCESS -> {
                        String usedModel = firstNonBlank(outcome.modelUsed(), model);
                        long totalElapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
                        log.info("AI流式响应: id={}, model={}, endpoint={}, effort={}, firstTokenMs={}, firstContentMs={}, reasoningChars={}, elapsedMs={}, tokens={}/{}/{} (cached={}, usageKnown={})",
                                outcome.requestId(), usedModel, shortEndpointMode(endpoint),
                                currentEffort != null ? currentEffort : "auto",
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                totalElapsedMs, outcome.promptTokens(), outcome.completionTokens(),
                                outcome.totalTokens(), outcome.cachedTokens(), outcome.usageKnown());
                        recordChatDiagnostics(scene, endpoint, true, 200,
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                totalElapsedMs, outcome.finishReason(), outcome.usageKnown(),
                                fallbackUsed, compatFallback, currentEffort, "SUCCESS", "NONE");
                        return new AiChatResult(
                                outcome.content(), usedModel, endpoint,
                                outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                                totalElapsedMs, currentEffort, false, List.of(), null, outcome.cachedTokens()
                        );
                    }
                    case INPLACE_JSON_SUCCESS -> {
                        // 网关忽略 stream=true 直接返回 HTTP 200 普通 JSON：原地统一校验与解析，绝不重复发送第二次请求
                        AiInvocationDiagnostics.CompatFallback inPlaceCompat =
                                compatFallback == AiInvocationDiagnostics.CompatFallback.NONE
                                        ? AiInvocationDiagnostics.CompatFallback.NON_SSE_JSON_INPLACE
                                        : compatFallback;
                        return handleJsonChat200Response(scene, outcome.rawBody(), endpoint, false,
                                model, providerId, startMs, currentEffort, fallbackUsed, inPlaceCompat);
                    }
                    case HTTP_ERROR -> {
                        status = outcome.httpStatus();
                        errBody = outcome.rawBody();
                        log.warn("AI 流式主端点返回非 200: status={}, endpoint={}, body={}", status, endpoint,
                                sanitizeDiagnosticText(errBody, apiKey, customHeaders, 360));
                    }
                    case CANCELLED -> {
                        recordChatDiagnostics(scene, endpoint, true, outcome.httpStatus(),
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                Math.max(1L, System.currentTimeMillis() - startMs), outcome.finishReason(), outcome.usageKnown(),
                                fallbackUsed, compatFallback, currentEffort, "CANCELLED", "CANCELLED");
                        throw new AiInvocationException(-1, "CANCELLED", false, false, providerId, model,
                                "用户已取消", outcome.cause(),
                                outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                                outcome.cachedTokens(), outcome.usageKnown());
                    }
                    case INTERRUPTED -> {
                        recordChatDiagnostics(scene, endpoint, true, outcome.httpStatus(),
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                Math.max(1L, System.currentTimeMillis() - startMs), outcome.finishReason(), outcome.usageKnown(),
                                fallbackUsed, compatFallback, currentEffort, "INTERRUPTED", "INTERRUPTED");
                        throw new AiInvocationException(-1, "INTERRUPTED", false, false, providerId, model,
                                "AI请求失败：请求已中断", outcome.cause(),
                                outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                                outcome.cachedTokens(), outcome.usageKnown());
                    }
                    case TIMEOUT -> {
                        AiChatStreamClient.TimeoutKind tk = outcome.timeoutKind() != null
                                ? outcome.timeoutKind() : AiChatStreamClient.TimeoutKind.TOTAL;
                        String code = switch (tk) {
                            case FIRST_TOKEN -> "TIMEOUT_FIRST_TOKEN";
                            case IDLE -> "TIMEOUT_IDLE";
                            case TOTAL -> "TIMEOUT_TOTAL";
                        };
                        boolean retryable = (tk == AiChatStreamClient.TimeoutKind.FIRST_TOKEN)
                                && !outcome.receivedMeaningfulDelta();
                        recordChatDiagnostics(scene, endpoint, true, outcome.httpStatus(),
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                Math.max(1L, System.currentTimeMillis() - startMs), outcome.finishReason(), outcome.usageKnown(),
                                fallbackUsed, compatFallback, currentEffort, code, code);
                        throw new AiInvocationException(-1, code, retryable, false, providerId, model,
                                "AI请求失败：" + outcome.errorMessage(), outcome.cause(),
                                outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                                outcome.cachedTokens(), outcome.usageKnown());
                    }
                    case OUTPUT_TRUNCATED, CONTENT_FILTERED -> {
                        String code = outcome.kind() == AiChatStreamClient.OutcomeKind.CONTENT_FILTERED
                                ? "CONTENT_FILTERED" : "OUTPUT_TRUNCATED";
                        recordChatDiagnostics(scene, endpoint, true, outcome.httpStatus(),
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                Math.max(1L, System.currentTimeMillis() - startMs), outcome.finishReason(), outcome.usageKnown(),
                                fallbackUsed, compatFallback, currentEffort, code, code);
                        throw new AiInvocationException(200, code, false, false, providerId, model,
                                "AI请求失败：" + outcome.errorMessage(), outcome.cause(),
                                outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                                outcome.cachedTokens(), outcome.usageKnown());
                    }
                    case STREAM_ERROR_EVENT -> {
                        SseErrorClassification cls = classifySseErrorEvent(
                                outcome.sseErrorStatus(), outcome.sseErrorCode(), outcome.errorMessage(),
                                outcome.receivedMeaningfulDelta());
                        recordChatDiagnostics(scene, endpoint, true, cls.httpStatus(),
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                Math.max(1L, System.currentTimeMillis() - startMs), outcome.finishReason(), outcome.usageKnown(),
                                fallbackUsed, compatFallback, currentEffort, "SSE_ERROR", cls.errorCode());
                        String sanitizedMsg = sanitizeDiagnosticText(outcome.errorMessage(), apiKey, customHeaders, 220);
                        throw new AiInvocationException(cls.httpStatus(), cls.errorCode(), cls.retryable(), cls.quotaExhausted(),
                                providerId, model,
                                "AI请求失败（流内错误" + (cls.httpStatus() > 0 ? " " + cls.httpStatus() : "") + "）：" + sanitizedMsg,
                                outcome.cause(),
                                outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                                outcome.cachedTokens(), outcome.usageKnown());
                    }
                    case STREAM_INTERRUPTED, EMPTY_RESPONSE -> {
                        boolean isEmpty = outcome.kind() == AiChatStreamClient.OutcomeKind.EMPTY_RESPONSE;
                        String code = isEmpty ? "EMPTY_RESPONSE" : "STREAM_INTERRUPTED";
                        boolean retryable = !outcome.receivedMeaningfulDelta() && !isEmpty;
                        recordChatDiagnostics(scene, endpoint, true, outcome.httpStatus(),
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                Math.max(1L, System.currentTimeMillis() - startMs), outcome.finishReason(), outcome.usageKnown(),
                                fallbackUsed, compatFallback, currentEffort, code, code);
                        String sanitizedMsg = sanitizeDiagnosticText(outcome.errorMessage(), apiKey, customHeaders, 200);
                        throw new AiInvocationException(-1, code, retryable, false, providerId, model,
                                "AI请求失败：" + (!sanitizedMsg.isBlank() ? sanitizedMsg : "流式生成中途断开"), outcome.cause(),
                                outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                                outcome.cachedTokens(), outcome.usageKnown());
                    }
                    case NETWORK_ERROR -> {
                        boolean retryable = !outcome.receivedMeaningfulDelta();
                        String code = outcome.receivedMeaningfulDelta() ? "STREAM_INTERRUPTED" : "NETWORK_ERROR";
                        recordChatDiagnostics(scene, endpoint, true, outcome.httpStatus(),
                                outcome.firstTokenMs(), outcome.firstContentMs(), outcome.reasoningChars(),
                                Math.max(1L, System.currentTimeMillis() - startMs), outcome.finishReason(), outcome.usageKnown(),
                                fallbackUsed, compatFallback, currentEffort, code, code);
                        throw new AiInvocationException(-1, code, retryable, false, providerId, model,
                                "AI请求失败：网络连接失败（" + sanitizeDiagnosticText(outcome.errorMessage(), apiKey, customHeaders, 180) + "）",
                                outcome.cause(),
                                outcome.promptTokens(), outcome.completionTokens(), outcome.totalTokens(),
                                outcome.cachedTokens(), outcome.usageKnown());
                    }
                }
            } else {
                RawJsonResponse response = invokeHttpWithDeadline(
                        endpoint, apiKey, model, proxyDirective, currentEffort, systemPrompt, userPrompt,
                        isResponses, includeTemperature, includeResponseFormat, timeoutSeconds, deadlineNanos, customHeaders
                );
                if (response == null) {
                    long elapsed = Math.max(1L, System.currentTimeMillis() - startMs);
                    recordChatDiagnostics(scene, endpoint, false, -1, -1L, -1L, 0, elapsed, "",
                            false, fallbackUsed, compatFallback, currentEffort, "TIMEOUT_TOTAL", "TIMEOUT");
                    throw new AiInvocationException(-1, "TIMEOUT", attempt == 0, false, providerId, model,
                            "AI 请求超时（剩余预算不足）", null);
                }
                if (response.statusCode() == 200) {
                    return handleJsonChat200Response(scene, response.body(), endpoint, isResponses,
                            model, providerId, startMs, currentEffort, fallbackUsed, compatFallback);
                }
                status = response.statusCode();
                errBody = response.body();
                log.warn("AI 端点返回非 200: status={}, endpoint={}, body={}", status, endpoint,
                        sanitizeDiagnosticText(errBody, apiKey, customHeaders, 360));
            }

            // 遇可兜底错误（429 / 402 / 502 / 503 / 504）立即早退给外层单跳兜底，严禁在内层切换端点放大请求
            if (isRetryableHttpStatus(status)) {
                AiInvocationException httpEx = buildHttpInvocationException(status, errBody, apiKey, customHeaders, providerId, model, "AI请求失败");
                recordChatDiagnostics(scene, endpoint, useStream, status, -1L, -1L, 0,
                        Math.max(1L, System.currentTimeMillis() - startMs), "", false,
                        fallbackUsed, compatFallback, currentEffort, "HTTP_ERROR", httpEx.getErrorCode());
                throw httpEx;
            }

            // 1) 定向参数兼容退避（同一总 deadlineNanos 内执行，按明确错误参数优先定向降级，不误伤其他参数）
            if (status == 400 || status == 422) {
                if (useStream && includeStreamOptions && isStreamOptionsError(errBody)) {
                    log.warn("检测到网关不支持 stream_options，仅移除 stream_options 继续流式重试: {}", shortEndpointMode(endpoint));
                    includeStreamOptions = false;
                    compatFallback = AiInvocationDiagnostics.CompatFallback.STRIP_STREAM_OPTIONS;
                    continue;
                }
                if (useStream && isStreamingUnsupportedError(errBody)) {
                    log.warn("检测到网关不支持流式参数，退回非流式重试: {}", shortEndpointMode(endpoint));
                    useStream = false;
                    includeStreamOptions = false;
                    compatFallback = AiInvocationDiagnostics.CompatFallback.NON_STREAM_FALLBACK;
                    continue;
                }
                if ("none".equals(currentEffort) && !triedEffortMinimal && isReasoningEffortError(errBody)) {
                    log.warn("检测到网关不接受 reasoning_effort=none，定向降级为 minimal 重试: {}", shortEndpointMode(endpoint));
                    currentEffort = "minimal";
                    triedEffortMinimal = true;
                    compatFallback = AiInvocationDiagnostics.CompatFallback.EFFORT_NONE_TO_MINIMAL;
                    continue;
                }
                if (currentEffort != null && isReasoningEffortError(errBody)) {
                    log.warn("检测到网关不支持当前思考强度参数，仅移除 reasoning_effort 重试: {}", shortEndpointMode(endpoint));
                    currentEffort = null;
                    compatFallback = AiInvocationDiagnostics.CompatFallback.STRIP_REASONING_EFFORT;
                    continue;
                }
                if (includeResponseFormat && isResponseFormatError(errBody)) {
                    log.warn("检测到网关不支持 response_format，仅移除 response_format 重试: {}", shortEndpointMode(endpoint));
                    includeResponseFormat = false;
                    compatFallback = AiInvocationDiagnostics.CompatFallback.STRIP_OPTIONAL_PARAMS;
                    continue;
                }
                if (includeTemperature && isTemperatureError(errBody)) {
                    log.warn("检测到网关不支持 temperature，仅移除 temperature 重试: {}", shortEndpointMode(endpoint));
                    includeTemperature = false;
                    compatFallback = AiInvocationDiagnostics.CompatFallback.STRIP_OPTIONAL_PARAMS;
                    continue;
                }
                if (useStream && includeStreamOptions && isParameterCompatibilityError(errBody)) {
                    log.warn("检测到通用参数兼容错误，优先仅移除 stream_options 继续流式重试: {}", shortEndpointMode(endpoint));
                    includeStreamOptions = false;
                    compatFallback = AiInvocationDiagnostics.CompatFallback.STRIP_STREAM_OPTIONS;
                    continue;
                }
                if ((includeTemperature || includeResponseFormat || currentEffort != null) && isParameterCompatibilityError(errBody)) {
                    log.warn("检测到参数兼容性错误，剥离 temperature/response_format/reasoning 重试同一端点: {}", shortEndpointMode(endpoint));
                    includeTemperature = false;
                    includeResponseFormat = false;
                    currentEffort = null;
                    compatFallback = AiInvocationDiagnostics.CompatFallback.STRIP_OPTIONAL_PARAMS;
                    continue;
                }
            }

            // 2) 端点协议不兼容（Chat Completions ↔ Responses API）时自动切换备用端点重试一次
            if (!switchedEndpoint && !endpoint.equals(fallbackEndpoint) && shouldTryFallbackEndpoint(status, errBody)) {
                log.warn("自动切换兼容端点重试: {} -> {}", shortEndpointMode(endpoint), shortEndpointMode(fallbackEndpoint));
                endpoint = fallbackEndpoint;
                isResponses = isResponsesEndpoint(endpoint);
                useStream = false;
                includeStreamOptions = false;
                includeTemperature = false;
                includeResponseFormat = false;
                switchedEndpoint = true;
                compatFallback = AiInvocationDiagnostics.CompatFallback.SWITCH_ENDPOINT;
                continue;
            }

            break;
        }

        AiInvocationException httpEx = buildHttpInvocationException(status, errBody, apiKey, customHeaders, providerId, model, "AI请求失败");
        recordChatDiagnostics(scene, endpoint, useStream, status, -1L, -1L, 0,
                Math.max(1L, System.currentTimeMillis() - startMs), "", false,
                fallbackUsed, compatFallback, currentEffort, "HTTP_ERROR", httpEx.getErrorCode());
        throw httpEx;
    }

    private void recordChatDiagnostics(
            AiScene scene,
            String endpoint,
            boolean stream,
            int httpStatus,
            long firstTokenMs,
            long firstContentMs,
            int reasoningChars,
            long elapsedMs,
            String finishReason,
            boolean usageKnown,
            boolean fallbackUsed,
            AiInvocationDiagnostics.CompatFallback compatFallback,
            String reasoningEffortApplied,
            String result,
            String errorCode
    ) {
        AiInvocationDiagnostics.record(diagnosticsService, new AiInvocationDiagnostics.Summary(
                AiInvocationDiagnostics.sceneName(scene),
                AiInvocationDiagnostics.EndpointKind.fromUrl(endpoint),
                stream,
                httpStatus,
                firstTokenMs,
                firstContentMs,
                reasoningChars,
                elapsedMs,
                finishReason,
                usageKnown,
                fallbackUsed,
                compatFallback,
                reasoningEffortApplied,
                result,
                errorCode
        ));
    }

    private record SseErrorClassification(int httpStatus, String errorCode, boolean retryable, boolean quotaExhausted) {}

    /**
     * 对 HTTP 200 SSE 内部携带的 error 事件按 T-31 容灾红线精确分类：
     * 鉴权/权限/模型不存在/参数错与未知错误一律禁止兜底；仅在未输出任何有效内容且命中明确可重试故障时允许兜底。
     */
    static SseErrorClassification classifySseErrorEvent(
            int sseStatus,
            String sseCode,
            String sseMessage,
            boolean receivedMeaningfulDelta
    ) {
        String codeLower = sseCode != null ? sseCode.trim().toLowerCase(Locale.ROOT) : "";
        String msgLower = sseMessage != null ? sseMessage.trim().toLowerCase(Locale.ROOT) : "";
        String combined = codeLower + " " + msgLower;

        if (sseStatus == 401
                || combined.contains("invalid_api_key")
                || combined.contains("incorrect_api_key")
                || combined.contains("invalid api key")
                || combined.contains("authentication")
                || combined.contains("unauthorized")) {
            return new SseErrorClassification(sseStatus > 0 ? sseStatus : 401, "HTTP_401", false, false);
        }
        if (sseStatus == 403
                || combined.contains("forbidden")
                || combined.contains("permission")
                || combined.contains("access_denied")) {
            return new SseErrorClassification(sseStatus > 0 ? sseStatus : 403, "HTTP_403", false, false);
        }
        if (sseStatus == 404
                || combined.contains("model_not_found")
                || combined.contains("model not found")
                || combined.contains("does not exist")) {
            return new SseErrorClassification(sseStatus > 0 ? sseStatus : 404, "HTTP_404", false, false);
        }
        if (sseStatus == 400 || sseStatus == 422
                || combined.contains("invalid_request")
                || combined.contains("invalid_parameter")
                || combined.contains("context_length")
                || combined.contains("bad_request")) {
            int st = sseStatus > 0 ? sseStatus : 400;
            return new SseErrorClassification(st, "HTTP_" + st, false, false);
        }

        if (sseStatus == 402
                || combined.contains("insufficient_quota")
                || combined.contains("insufficient_balance")
                || combined.contains("insufficient balance")
                || combined.contains("payment_required")
                || combined.contains("余额不足")
                || combined.contains("额度不足")) {
            return new SseErrorClassification(402, "HTTP_402", !receivedMeaningfulDelta, true);
        }
        if (sseStatus == 429
                || combined.contains("rate_limit")
                || combined.contains("rate limit")
                || combined.contains("too_many_requests")
                || combined.contains("too many requests")
                || combined.contains("限流")) {
            return new SseErrorClassification(429, "HTTP_429", !receivedMeaningfulDelta, false);
        }
        if (sseStatus == 502 || sseStatus == 503 || sseStatus == 504
                || combined.contains("overloaded")
                || combined.contains("service_unavailable")
                || combined.contains("service unavailable")
                || combined.contains("bad_gateway")
                || combined.contains("bad gateway")
                || combined.contains("gateway_timeout")
                || combined.contains("gateway timeout")
                || combined.contains("server_error")
                || combined.contains("internal_error")) {
            int st = sseStatus >= 500 ? sseStatus : 503;
            return new SseErrorClassification(st, "HTTP_" + st, !receivedMeaningfulDelta, false);
        }

        // 未知 SSE 错误统一收敛为白名单枚举 SSE_UNKNOWN，禁止远端自由字符串进入诊断摘要
        return new SseErrorClassification(sseStatus > 0 ? sseStatus : 200, "SSE_UNKNOWN", false, false);
    }

    /**
     * 统一处理 HTTP 200 普通 JSON 返回（覆盖非流式主路、流式降级非流式、200 普通 JSON 原地解析）：
     * 严格按「先提取 usage → 再校验非正常结束原因（length/content_filter）→ 最后校验正文非空」顺序执行。
     */
    private AiChatResult handleJsonChat200Response(
            AiScene scene,
            String rawBody,
            String endpoint,
            boolean isResponses,
            String requestedModel,
            String providerId,
            long startMs,
            String appliedEffort,
            boolean fallbackUsed,
            AiInvocationDiagnostics.CompatFallback compatFallback
    ) {
        JSONObject responseObject = new JSONObject(rawBody);
        String requestId = responseObject.optString("id");
        long created = responseObject.optLong("created", responseObject.optLong("created_at", 0));
        String usedModel = firstNonBlank(responseObject.optString("model", null), requestedModel);

        JSONObject usageObject = responseObject.optJSONObject("usage");
        int promptTokens = usageObject != null
                ? usageObject.optInt("prompt_tokens", usageObject.optInt("input_tokens", -1)) : -1;
        int completionTokens = usageObject != null
                ? usageObject.optInt("completion_tokens", usageObject.optInt("output_tokens", -1)) : -1;
        int totalTokens = usageObject != null ? usageObject.optInt("total_tokens", -1) : -1;
        if (totalTokens < 0 && promptTokens >= 0 && completionTokens >= 0) {
            totalTokens = promptTokens + completionTokens;
        }
        int cachedTokens = extractCachedTokens(usageObject);
        boolean usageKnown = totalTokens >= 0 || promptTokens >= 0 || completionTokens >= 0;

        long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
        String finishReason = extractFinishReason(responseObject);
        String lowerFr = finishReason.toLowerCase(Locale.ROOT);

        if ("length".equals(lowerFr) || "max_tokens".equals(lowerFr)) {
            recordChatDiagnostics(scene, endpoint, false, 200, -1L, -1L, 0,
                    elapsedMs, finishReason, usageKnown,
                    fallbackUsed, compatFallback, appliedEffort, "OUTPUT_TRUNCATED", "OUTPUT_TRUNCATED");
            throw new AiInvocationException(200, "OUTPUT_TRUNCATED", false, false, providerId, usedModel,
                    "AI请求失败：输出达到模型长度上限被截断", null,
                    promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown);
        }
        if ("content_filter".equals(lowerFr)) {
            recordChatDiagnostics(scene, endpoint, false, 200, -1L, -1L, 0,
                    elapsedMs, finishReason, usageKnown,
                    fallbackUsed, compatFallback, appliedEffort, "CONTENT_FILTERED", "CONTENT_FILTERED");
            throw new AiInvocationException(200, "CONTENT_FILTERED", false, false, providerId, usedModel,
                    "AI请求失败：服务商内容审核拦截，未能完整返回内容", null,
                    promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown);
        }

        String responseContent = extractResponseText(responseObject, isResponses);
        if (responseContent == null || responseContent.isBlank()) {
            recordChatDiagnostics(scene, endpoint, false, 200, -1L, -1L, 0,
                    elapsedMs, finishReason, usageKnown,
                    fallbackUsed, compatFallback, appliedEffort, "EMPTY_RESPONSE", "EMPTY_RESPONSE");
            throw new AiInvocationException(200, "EMPTY_RESPONSE", false, false, providerId, usedModel,
                    "AI 返回内容为空（模型：" + usedModel + "）", null,
                    promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown);
        }

        LocalDateTime createdTime = created > 0
                ? Instant.ofEpochSecond(created).atZone(ZoneId.systemDefault()).toLocalDateTime()
                : LocalDateTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        log.info("AI响应: id={}, time={}, model={}, endpoint={}, effort={}, webSearch=false(0), elapsedMs={}, tokens={}/{}/{} (cached={})",
                requestId, createdTime.format(formatter), usedModel, shortEndpointMode(endpoint),
                appliedEffort != null ? appliedEffort : "auto",
                elapsedMs, promptTokens, completionTokens, totalTokens, cachedTokens);

        recordChatDiagnostics(scene, endpoint, false, 200, -1L, -1L, 0,
                elapsedMs, finishReason, usageKnown,
                fallbackUsed, compatFallback, appliedEffort, "SUCCESS", "NONE");

        return new AiChatResult(responseContent, usedModel, endpoint, promptTokens, completionTokens, totalTokens,
                elapsedMs, appliedEffort, false, List.of(), null, cachedTokens);
    }

    private static String extractFinishReason(JSONObject root) {
        if (root == null) return "";
        JSONArray choices = root.optJSONArray("choices");
        if (choices != null && !choices.isEmpty()) {
            JSONObject first = choices.optJSONObject(0);
            if (first != null && !first.isNull("finish_reason")) {
                String fr = first.optString("finish_reason", "").trim();
                if (!fr.isEmpty() && !"null".equalsIgnoreCase(fr)) return fr;
            }
        }
        String status = root.optString("status", "").trim();
        return status.isEmpty() ? "" : status;
    }

    private RawJsonResponse invokeHttpWithDeadline(
            String endpoint,
            String apiKey,
            String model,
            ProxyDirective proxyDirective,
            String reasoningEffort,
            String systemPrompt,
            String userPrompt,
            boolean useResponsesFormat,
            boolean includeTemperature,
            boolean includeJsonResponseFormat,
            int timeoutSeconds,
            long deadlineNanos,
            Map<String, String> customHeaders
    ) throws Exception {
        JSONObject requestData = buildRequestPayload(
                model, systemPrompt, userPrompt, useResponsesFormat,
                includeTemperature, includeJsonResponseFormat, reasoningEffort
        );
        return sendWithinDeadline(endpoint, apiKey, toLegacyProxyCompat(proxyDirective),
                proxyDirective, requestData, deadlineNanos, timeoutSeconds, customHeaders);
    }

    /**
     * 构造 Chat Completions / Responses 请求体（公开便于单测断言 reasoning_effort 与 reasoning.effort 字段）。
     */
    public static JSONObject buildRequestPayload(
            String model,
            String systemPrompt,
            String userPrompt,
            boolean useResponsesFormat,
            boolean includeTemperature,
            boolean includeJsonResponseFormat,
            String reasoningEffort
    ) {
        JSONObject requestData = new JSONObject();
        requestData.put("model", model);
        if (includeTemperature) {
            requestData.put("temperature", 0.35);
        }
        String normalizedEffort = normalizeReasoningEffort(reasoningEffort);

        if (useResponsesFormat) {
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                requestData.put("instructions", systemPrompt);
            }
            requestData.put("input", userPrompt != null ? userPrompt : "");
            if (normalizedEffort != null) {
                JSONObject reasoning = new JSONObject();
                reasoning.put("effort", normalizedEffort);
                requestData.put("reasoning", reasoning);
            }
        } else {
            JSONArray messages = new JSONArray();
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                JSONObject sys = new JSONObject();
                sys.put("role", "system");
                sys.put("content", systemPrompt);
                messages.put(sys);
            }
            JSONObject usr = new JSONObject();
            usr.put("role", "user");
            usr.put("content", userPrompt != null ? userPrompt : "");
            messages.put(usr);
            requestData.put("messages", messages);
            if (includeJsonResponseFormat) {
                JSONObject rf = new JSONObject();
                rf.put("type", "json_object");
                requestData.put("response_format", rf);
            }
            if (normalizedEffort != null) {
                requestData.put("reasoning_effort", normalizedEffort);
            }
        }
        return requestData;
    }

    private AiChatResult parseSuccessResponse(
            String rawBody,
            String endpoint,
            boolean isResponses,
            String requestedModel,
            long startMs,
            String appliedEffort
    ) {
        return parseSuccessResponse(rawBody, endpoint, isResponses, requestedModel, startMs, appliedEffort, false);
    }

    private AiChatResult parseSuccessResponse(
            String rawBody,
            String endpoint,
            boolean isResponses,
            String requestedModel,
            long startMs,
            String appliedEffort,
            boolean requestedWebSearch
    ) {
        JSONObject responseObject = new JSONObject(rawBody);
        String requestId = responseObject.optString("id");
        long created = responseObject.optLong("created", responseObject.optLong("created_at", 0));
        String usedModel = firstNonBlank(responseObject.optString("model", null), requestedModel);

        String responseContent = extractResponseText(responseObject, isResponses);
        if (responseContent == null || responseContent.isBlank()) {
            throw new RuntimeException("AI 返回内容为空（模型：" + usedModel + "）");
        }

        List<WebCitation> citations = extractWebCitations(responseObject);
        boolean searchExecuted = requestedWebSearch && (hasWebSearchCallItem(responseObject) || !citations.isEmpty());

        JSONObject usageObject = responseObject.optJSONObject("usage");
        int promptTokens = usageObject != null
                ? usageObject.optInt("prompt_tokens", usageObject.optInt("input_tokens", -1)) : -1;
        int completionTokens = usageObject != null
                ? usageObject.optInt("completion_tokens", usageObject.optInt("output_tokens", -1)) : -1;
        int totalTokens = usageObject != null ? usageObject.optInt("total_tokens", -1) : -1;
        if (totalTokens < 0 && promptTokens >= 0 && completionTokens >= 0) {
            totalTokens = promptTokens + completionTokens;
        }
        int cachedTokens = extractCachedTokens(usageObject);

        long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
        LocalDateTime createdTime = created > 0
                ? Instant.ofEpochSecond(created).atZone(ZoneId.systemDefault()).toLocalDateTime()
                : LocalDateTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        log.info("AI响应: id={}, time={}, model={}, endpoint={}, effort={}, webSearch={}({}), elapsedMs={}, tokens={}/{}/{} (cached={})",
                requestId, createdTime.format(formatter), usedModel, shortEndpointMode(endpoint),
                appliedEffort != null ? appliedEffort : "auto",
                searchExecuted, citations.size(),
                elapsedMs, promptTokens, completionTokens, totalTokens, cachedTokens);

        return new AiChatResult(responseContent, usedModel, endpoint, promptTokens, completionTokens, totalTokens,
                elapsedMs, appliedEffort, searchExecuted, citations, null, cachedTokens);
    }

    public static int extractCachedTokens(JSONObject usageObject) {
        if (usageObject == null) return 0;
        JSONObject promptDetails = usageObject.optJSONObject("prompt_tokens_details");
        if (promptDetails != null && promptDetails.has("cached_tokens")) {
            return Math.max(0, promptDetails.optInt("cached_tokens", 0));
        }
        JSONObject inputDetails = usageObject.optJSONObject("input_tokens_details");
        if (inputDetails != null && inputDetails.has("cached_tokens")) {
            return Math.max(0, inputDetails.optInt("cached_tokens", 0));
        }
        if (usageObject.has("prompt_cache_hit_tokens")) {
            return Math.max(0, usageObject.optInt("prompt_cache_hit_tokens", 0));
        }
        if (usageObject.has("cache_read_input_tokens")) {
            return Math.max(0, usageObject.optInt("cache_read_input_tokens", 0));
        }
        return 0;
    }

    /**
     * 从 OpenAI / 火山豆包 / 百炼 Responses API、百炼原生 search_info、智谱 web_search/search_result、
     * 腾讯混元 search_info、百度千帆 search_results/references、OpenRouter annotations 及 Gemini groundingMetadata
     * 中统一提取真实网页引用链接（严格防幻觉白名单来源）。
     */
    public static List<WebCitation> extractWebCitations(JSONObject root) {
        if (root == null) return List.of();
        Map<String, WebCitation> byUrl = new LinkedHashMap<>();

        // 1. OpenAI / 火山豆包 / 百炼 Responses API: output[] 数组
        JSONArray output = root.optJSONArray("output");
        if (output != null) {
            for (int i = 0; i < output.length(); i++) {
                JSONObject item = output.optJSONObject(i);
                if (item == null) continue;
                JSONArray content = item.optJSONArray("content");
                if (content != null) {
                    for (int j = 0; j < content.length(); j++) {
                        JSONObject part = content.optJSONObject(j);
                        if (part == null) continue;
                        collectAnnotations(part.optJSONArray("annotations"), byUrl);
                    }
                }
                JSONObject action = item.optJSONObject("action");
                if (action != null) {
                    collectSources(action.optJSONArray("sources"), byUrl);
                    collectSources(action.optJSONArray("results"), byUrl);
                }
                collectSources(item.optJSONArray("sources"), byUrl);
                collectSources(item.optJSONArray("results"), byUrl);
                collectSources(item.optJSONArray("search_results"), byUrl);
                collectSearchInfo(item.opt("search_info"), byUrl);
            }
        }

        // 2. 阿里云百炼 DashScope 原生接口: output 对象（含 output.search_info.search_results[]）
        JSONObject outputObj = root.optJSONObject("output");
        if (outputObj != null) {
            collectSearchInfo(outputObj.opt("search_info"), byUrl);
            collectSources(outputObj.optJSONArray("search_results"), byUrl);
            JSONArray outChoices = outputObj.optJSONArray("choices");
            if (outChoices != null && !outChoices.isEmpty()) {
                JSONObject first = outChoices.optJSONObject(0);
                JSONObject msg = first != null ? first.optJSONObject("message") : null;
                if (msg != null) {
                    collectAnnotations(msg.optJSONArray("annotations"), byUrl);
                }
            }
        }

        // 3. Chat Completions: choices[0].message.annotations[] / citations[] / search_results[]
        JSONArray choices = root.optJSONArray("choices");
        if (choices != null && !choices.isEmpty()) {
            JSONObject first = choices.optJSONObject(0);
            if (first != null) {
                JSONObject msg = first.optJSONObject("message");
                if (msg != null) {
                    collectAnnotations(msg.optJSONArray("annotations"), byUrl);
                    collectSources(msg.optJSONArray("citations"), byUrl);
                    collectSources(msg.optJSONArray("search_results"), byUrl);
                }
            }
        }

        // 4. 顶层联网引用：Perplexity/中转 citations、智谱 web_search/search_result、混元 search_info、千帆 search_results/references
        collectSources(root.optJSONArray("citations"), byUrl);
        collectSources(root.optJSONArray("web_search"), byUrl);
        collectSources(root.optJSONArray("search_result"), byUrl);
        collectSources(root.optJSONArray("search_results"), byUrl);
        collectSources(root.optJSONArray("references"), byUrl);
        collectSearchInfo(root.opt("search_info"), byUrl);

        // 5. Gemini groundingMetadata.groundingChunks[].web
        JSONObject grounding = root.optJSONObject("groundingMetadata");
        if (grounding == null) {
            JSONArray candidates = root.optJSONArray("candidates");
            if (candidates != null && !candidates.isEmpty() && candidates.optJSONObject(0) != null) {
                grounding = candidates.optJSONObject(0).optJSONObject("groundingMetadata");
            }
        }
        if (grounding != null) {
            JSONArray chunks = grounding.optJSONArray("groundingChunks");
            if (chunks != null) {
                for (int i = 0; i < chunks.length(); i++) {
                    JSONObject c = chunks.optJSONObject(i);
                    JSONObject web = c != null ? c.optJSONObject("web") : null;
                    if (web != null) {
                        addCitation(byUrl, web.optString("title", ""), web.optString("uri", web.optString("url", "")), "", "", "");
                    }
                }
            }
        }
        return new ArrayList<>(byUrl.values());
    }

    private static boolean hasWebSearchCallItem(JSONObject root) {
        if (root == null) return false;
        JSONArray output = root.optJSONArray("output");
        if (output != null) {
            for (int i = 0; i < output.length(); i++) {
                JSONObject item = output.optJSONObject(i);
                if (item == null) continue;
                String t = item.optString("type", "").toLowerCase(Locale.ROOT);
                if (t.contains("web_search")) return true;
            }
        }
        JSONObject outputObj = root.optJSONObject("output");
        if (outputObj != null && outputObj.has("search_info") && !outputObj.isNull("search_info")) {
            return true;
        }
        JSONObject usage = root.optJSONObject("usage");
        if (usage != null) {
            JSONObject plugins = usage.optJSONObject("plugins");
            JSONObject searchPlugin = plugins != null ? plugins.optJSONObject("search") : null;
            if (searchPlugin != null && searchPlugin.optInt("count", 0) > 0) return true;
            JSONObject xTools = usage.optJSONObject("x_tools");
            JSONObject wsTool = xTools != null ? xTools.optJSONObject("web_search") : null;
            if (wsTool != null && wsTool.optInt("count", 0) > 0) return true;
        }
        if (hasNonEmptyArray(root, "web_search") || hasNonEmptyArray(root, "search_result")
                || hasNonEmptyArray(root, "search_results") || hasNonEmptyArray(root, "references")) {
            return true;
        }
        Object searchInfo = root.opt("search_info");
        if (searchInfo instanceof JSONArray arr && !arr.isEmpty()) return true;
        if (searchInfo instanceof JSONObject obj && (hasNonEmptyArray(obj, "search_results") || hasNonEmptyArray(obj, "results"))) {
            return true;
        }
        return false;
    }

    private static boolean hasNonEmptyArray(JSONObject obj, String key) {
        JSONArray arr = obj.optJSONArray(key);
        return arr != null && !arr.isEmpty();
    }

    private static void collectSearchInfo(Object searchInfoObj, Map<String, WebCitation> byUrl) {
        if (searchInfoObj instanceof JSONArray arr) {
            collectSources(arr, byUrl);
        } else if (searchInfoObj instanceof JSONObject obj) {
            collectSources(obj.optJSONArray("search_results"), byUrl);
            collectSources(obj.optJSONArray("results"), byUrl);
        }
    }

    private static void collectAnnotations(JSONArray anns, Map<String, WebCitation> byUrl) {
        if (anns == null) return;
        for (int i = 0; i < anns.length(); i++) {
            JSONObject a = anns.optJSONObject(i);
            if (a == null) continue;
            JSONObject nested = a.optJSONObject("url_citation");
            JSONObject src = nested != null ? nested : a;
            String url = firstNonBlank(src.optString("url", ""), src.optString("link", ""));
            String title = firstNonBlank(src.optString("title", ""), src.optString("name", ""));
            String snippet = firstNonBlank(
                    src.optString("snippet", ""),
                    firstNonBlank(
                            src.optString("summary", ""),
                            firstNonBlank(src.optString("content", ""), src.optString("text", ""))
                    )
            );
            String date = cleanCitationDate(firstNonBlank(
                    src.optString("publish_date", ""),
                    firstNonBlank(
                            src.optString("publish_time", ""),
                            firstNonBlank(src.optString("published_date", ""), src.optString("date", ""))
                    )
            ));
            String sourceName = firstNonBlank(
                    src.optString("site_name", ""),
                    firstNonBlank(src.optString("media", ""), src.optString("source", ""))
            );
            addCitation(byUrl, title, url, snippet, date, sourceName);
        }
    }

    private static void collectSources(JSONArray arr, Map<String, WebCitation> byUrl) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            Object el = arr.opt(i);
            if (el instanceof String s) {
                addCitation(byUrl, "", s, "", "", "");
            } else if (el instanceof JSONObject obj) {
                String url = firstNonBlank(
                        obj.optString("url", ""),
                        firstNonBlank(obj.optString("link", ""), obj.optString("uri", ""))
                );
                String title = firstNonBlank(obj.optString("title", ""), obj.optString("name", ""));
                String snippet = firstNonBlank(
                        obj.optString("snippet", ""),
                        firstNonBlank(
                                obj.optString("content", ""),
                                firstNonBlank(obj.optString("summary", ""), obj.optString("text", ""))
                        )
                );
                String date = cleanCitationDate(firstNonBlank(
                        obj.optString("publish_date", ""),
                        firstNonBlank(
                                obj.optString("publish_time", ""),
                                firstNonBlank(
                                        obj.optString("published_date", ""),
                                        firstNonBlank(obj.optString("date", ""), obj.optString("datePublished", ""))
                                )
                        )
                ));
                String sourceName = firstNonBlank(
                        obj.optString("site_name", ""),
                        firstNonBlank(
                                obj.optString("media", ""),
                                firstNonBlank(obj.optString("source", ""), obj.optString("website", ""))
                        )
                );
                addCitation(byUrl, title, url, snippet, date, sourceName);
            }
        }
    }

    private static void addCitation(
            Map<String, WebCitation> byUrl,
            String title,
            String rawUrl,
            String snippet,
            String publishedDate,
            String sourceName
    ) {
        String url = normalizeCitationUrl(rawUrl);
        if (url == null) return;
        WebCitation incoming = new WebCitation(
                title != null ? title.trim() : "",
                url,
                snippet != null ? truncate(snippet.replaceAll("\\s+", " ").trim(), 280) : "",
                publishedDate != null ? publishedDate.trim() : "",
                sourceName != null ? sourceName.trim() : ""
        );
        mergeCitation(byUrl, incoming);
    }

    private static void mergeCitation(Map<String, WebCitation> byUrl, WebCitation incoming) {
        if (incoming == null || incoming.url() == null || incoming.url().isBlank()) return;
        String inTitle = incoming.title() != null ? incoming.title() : "";
        String inSnippet = incoming.snippet() != null ? incoming.snippet() : "";
        String inDate = incoming.publishedDate() != null ? incoming.publishedDate() : "";
        String inSource = incoming.sourceName() != null ? incoming.sourceName() : "";
        WebCitation existing = byUrl.get(incoming.url());
        if (existing == null) {
            byUrl.put(incoming.url(), new WebCitation(inTitle, incoming.url(), inSnippet, inDate, inSource));
            return;
        }
        String exTitle = existing.title() != null ? existing.title() : "";
        String exSnippet = existing.snippet() != null ? existing.snippet() : "";
        String exDate = existing.publishedDate() != null ? existing.publishedDate() : "";
        String exSource = existing.sourceName() != null ? existing.sourceName() : "";
        // 首次非空字段优先，后续同 URL 仅补齐缺失的标题/摘要/日期/站点名
        byUrl.put(incoming.url(), new WebCitation(
                !exTitle.isBlank() ? exTitle : inTitle,
                existing.url(),
                !exSnippet.isBlank() ? exSnippet : inSnippet,
                !exDate.isBlank() ? exDate : inDate,
                !exSource.isBlank() ? exSource : inSource
        ));
    }

    private static String normalizeCitationUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return null;
        return parseValidHttpUri(rawUrl.trim());
    }

    private static String parseValidHttpUri(String candidate) {
        if (candidate == null || candidate.isBlank()) return null;
        try {
            URI uri = URI.create(candidate);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            return uri.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String cleanCitationDate(String rawDate) {
        if (rawDate == null || rawDate.isBlank()) return "";
        String t = rawDate.trim();
        if (t.matches("\\d{4}-\\d{2}-\\d{2}(?:[T ].*)?")) {
            try {
                return LocalDate.parse(t.substring(0, 10)).toString();
            } catch (Exception ignore) {
                return "";
            }
        }
        if (t.matches("\\d{10}")) {
            try {
                long epochSec = Long.parseLong(t);
                if (epochSec >= 946684800L) {
                    return Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault()).toLocalDate().toString();
                }
            } catch (Exception ignore) {
                return "";
            }
        }
        return "";
    }

    /**
     * 统一解析 Chat Completions、OpenAI Responses API 与阿里云百炼 DashScope 原生接口响应正文，
     * 并自动清洗国产推理模型可能混入的 &lt;think&gt;...&lt;/think&gt; 思考过程标签。
     */
    public static String extractResponseText(JSONObject root, boolean preferResponses) {
        if (root == null) return "";
        if (preferResponses) {
            String fromResp = extractFromResponsesPayload(root);
            if (!fromResp.isBlank()) return stripThinkingBlocks(fromResp);
            String fromChat = extractFromChatChoices(root);
            if (!fromChat.isBlank()) return stripThinkingBlocks(fromChat);
            String fromDash = extractFromDashScopeNative(root);
            if (!fromDash.isBlank()) return stripThinkingBlocks(fromDash);
        } else {
            String fromChat = extractFromChatChoices(root);
            if (!fromChat.isBlank()) return stripThinkingBlocks(fromChat);
            String fromDash = extractFromDashScopeNative(root);
            if (!fromDash.isBlank()) return stripThinkingBlocks(fromDash);
            String fromResp = extractFromResponsesPayload(root);
            if (!fromResp.isBlank()) return stripThinkingBlocks(fromResp);
        }
        return "";
    }

    private static String extractFromDashScopeNative(JSONObject root) {
        JSONObject outputObj = root.optJSONObject("output");
        if (outputObj == null) return "";
        String fromChoices = extractFromChatChoices(outputObj);
        if (!fromChoices.isBlank()) return fromChoices;
        return outputObj.optString("text", "").trim();
    }

    /**
     * 丢弃前导思考段，保留结构化正文里的字面标签。
     */
    public static String stripThinkingBlocks(String rawText) {
        if (rawText == null || rawText.isBlank()) return "";
        String cleaned = rawText.strip();
        boolean strippedBlock = false;
        var prefix = LEADING_THINK_BLOCK.matcher(cleaned);
        while (prefix.find()) {
            strippedBlock = true;
            cleaned = cleaned.substring(prefix.end()).stripLeading();
            prefix = LEADING_THINK_BLOCK.matcher(cleaned);
        }
        if (cleaned.startsWith("{") || cleaned.startsWith("[") || cleaned.startsWith("```")) return cleaned;

        String lower = cleaned.toLowerCase(Locale.ROOT);
        if (lower.startsWith("<think>")) return "";
        if (strippedBlock) return cleaned;
        int closeIdx = lower.indexOf("</think>");
        return closeIdx >= 0 && !lower.substring(0, closeIdx).contains("<think>")
                ? cleaned.substring(closeIdx + "</think>".length()).strip() : cleaned;
    }

    private static String extractFromResponsesPayload(JSONObject root) {
        String outputText = root.optString("output_text", "");
        if (!outputText.isBlank()) {
            return outputText;
        }
        JSONArray output = root.optJSONArray("output");
        if (output == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < output.length(); i++) {
            JSONObject item = output.optJSONObject(i);
            if (item == null) continue;
            String directText = item.optString("text", "");
            if (!directText.isBlank() && !"reasoning".equalsIgnoreCase(item.optString("type"))) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(directText);
            }
            JSONArray content = item.optJSONArray("content");
            if (content != null) {
                for (int j = 0; j < content.length(); j++) {
                    JSONObject part = content.optJSONObject(j);
                    if (part == null) continue;
                    String partType = part.optString("type", "");
                    if ("output_text".equalsIgnoreCase(partType) || "text".equalsIgnoreCase(partType) || partType.isBlank()) {
                        String text = part.optString("text", "");
                        if (!text.isBlank()) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(text);
                        }
                    }
                }
            }
        }
        return sb.toString().trim();
    }

    private static String extractFromChatChoices(JSONObject root) {
        JSONArray choices = root.optJSONArray("choices");
        if (choices == null || choices.isEmpty()) return "";
        JSONObject first = choices.optJSONObject(0);
        if (first == null) return "";
        JSONObject msg = first.optJSONObject("message");
        if (msg == null) {
            return first.optString("text", "").trim();
        }
        Object contentObj = msg.opt("content");
        if (contentObj instanceof String s) {
            return s.trim();
        }
        if (contentObj instanceof JSONArray arr) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject part = arr.optJSONObject(i);
                if (part != null) {
                    String text = part.optString("text", "");
                    if (!text.isBlank()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(text);
                    }
                }
            }
            return sb.toString().trim();
        }
        return "";
    }

    /**
     * 从可能夹杂思考标签（<think>）、Markdown 代码块或前后解释文案的模型回复中稳健提取首个完整 JSON 对象。
     */
    public static JSONObject extractJsonObject(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            throw new IllegalArgumentException("AI 返回为空，无法解析 JSON");
        }
        String cleaned = stripThinkingBlocks(rawText);
        cleaned = CODE_FENCE_START.matcher(cleaned).replaceFirst("");
        cleaned = CODE_FENCE_END.matcher(cleaned).replaceFirst("").trim();

        if (cleaned.startsWith("{") && cleaned.endsWith("}")) {
            try {
                return new JSONObject(cleaned);
            } catch (Exception ignore) {
                // 继续走平衡括号扫描
            }
        }

        int start = -1;
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                if (depth == 0) start = i;
                depth++;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                    if (depth == 0 && start >= 0) {
                        String candidate = cleaned.substring(start, i + 1);
                        try {
                            return new JSONObject(candidate);
                        } catch (Exception ignore) {
                            start = -1;
                        }
                    }
                }
            }
        }
        throw new IllegalArgumentException("未能从 AI 回复中解析出合法 JSON 对象");
    }

    /**
     * 判断目标主机是否为本机或局域网私有地址（本地兼容网关 / Ollama 自动绕过 AI_PROXY）。
     */
    public static boolean isLocalOrPrivateHost(String host) {
        if (host == null || host.isBlank()) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        if ("localhost".equals(h) || "::1".equals(h) || "0.0.0.0".equals(h) || h.endsWith(".local")) {
            return true;
        }
        if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.")) {
            return true;
        }
        if (h.startsWith("172.")) {
            String[] parts = h.split("\\.");
            if (parts.length >= 2) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignore) {
                    return false;
                }
            }
        }
        return false;
    }

    HttpClient buildHttpClientForTesting(URI targetUri, ProxyDirective proxyDirective, int timeoutInSeconds) {
        return buildHttpClient(targetUri, proxyDirective, timeoutInSeconds);
    }

    private HttpClient buildHttpClient(URI targetUri, String overrideProxy, int timeoutInSeconds) {
        return buildHttpClient(targetUri, ProxyDirective.fromLegacyOverride(overrideProxy), timeoutInSeconds);
    }

    private HttpClient buildHttpClient(URI targetUri, ProxyDirective proxyDirective, int timeoutInSeconds) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(Math.min(30, Math.max(5, timeoutInSeconds))));
        // 避免明文 HTTP 的 h2c 升级头导致部分 OpenAI 兼容推理服务（如 uvicorn/httptools）丢弃 POST 正文
        if (targetUri != null && "http".equalsIgnoreCase(targetUri.getScheme())) {
            builder.version(HttpClient.Version.HTTP_1_1);
        }

        if (targetUri != null && isLocalOrPrivateHost(targetUri.getHost())) {
            log.debug("检测到本地/局域网 AI 端点 ({})，自动直连绕过 AI_PROXY", targetUri.getHost());
            return builder.build();
        }

        ProxyDirective directive = proxyDirective != null ? proxyDirective : ProxyDirective.followGlobal();
        if (directive.mode() == ProxyMode.DIRECT) {
            log.debug("凭证显式配置强制直连，跳过 AI_PROXY 与环境变量代理");
            return builder.build();
        }

        String proxyUrl;
        if (directive.mode() == ProxyMode.CUSTOM) {
            proxyUrl = directive.customProxyUrl();
        } else {
            proxyUrl = configService != null ? configService.getConfigValue("AI_PROXY") : null;
            if (proxyUrl == null || proxyUrl.isBlank()) {
                proxyUrl = System.getenv("AI_PROXY");
            }
        }
        if (proxyUrl != null && !proxyUrl.isBlank()) {
            try {
                String normalized = proxyUrl.trim();
                if (!normalized.contains("://")) {
                    normalized = "http://" + normalized;
                }
                URI proxyUri = URI.create(normalized);
                String scheme = proxyUri.getScheme() != null ? proxyUri.getScheme().toLowerCase(Locale.ROOT) : "";
                boolean validScheme = "http".equals(scheme) || "https".equals(scheme);
                if (validScheme && proxyUri.getHost() != null && !proxyUri.getHost().isBlank()
                        && proxyUri.getPort() > 0 && proxyUri.getPort() <= 65535) {
                    builder.proxy(ProxySelector.of(new InetSocketAddress(proxyUri.getHost(), proxyUri.getPort())));
                    log.debug("AI 请求使用显式代理: {}:{}", proxyUri.getHost(), proxyUri.getPort());
                } else if (directive.mode() == ProxyMode.CUSTOM) {
                    throw new IllegalArgumentException("自定义代理地址无效，请检查协议、主机与端口设置（例如 http://127.0.0.1:7897）");
                } else {
                    log.warn("全局 AI_PROXY 格式不完整（将回退默认网络出口）: {}", sanitizeProxyForLog(proxyUrl));
                }
            } catch (IllegalArgumentException e) {
                if (directive.mode() == ProxyMode.CUSTOM) {
                    throw new IllegalArgumentException("自定义代理地址无效，请检查协议、主机与端口设置（例如 http://127.0.0.1:7897）");
                }
                log.warn("解析全局 AI_PROXY 失败（将回退默认网络出口）: {}", sanitizeProxyForLog(proxyUrl));
            } catch (Exception e) {
                if (directive.mode() == ProxyMode.CUSTOM) {
                    throw new IllegalArgumentException("自定义代理地址无效，请检查协议、主机与端口设置（例如 http://127.0.0.1:7897）");
                }
                log.warn("解析全局 AI_PROXY 失败（将回退默认网络出口）: {}", sanitizeProxyForLog(proxyUrl));
            }
        }
        return builder.build();
    }

    private static String sanitizeProxyForLog(String rawProxy) {
        if (rawProxy == null || rawProxy.isBlank()) return "";
        return rawProxy.trim().replaceAll("://[^/@\\s]+@", "://***@");
    }

    static void applyAuthHeadersForStream(HttpRequest.Builder reqBuilder, String apiKey) {
        applyAuthHeaders(reqBuilder, apiKey);
    }

    static void applyCustomHeadersForStream(HttpRequest.Builder reqBuilder, Map<String, String> customHeaders) {
        applyCustomHeaders(reqBuilder, customHeaders);
    }

    private static void applyAuthHeaders(HttpRequest.Builder reqBuilder, String apiKey) {
        if (apiKey != null && !apiKey.isBlank()) {
            String trimmed = apiKey.trim();
            reqBuilder.header("Authorization", "Bearer " + trimmed);
            reqBuilder.header("api-key", trimmed);
        }
    }

    private static void applyCustomHeaders(HttpRequest.Builder reqBuilder, Map<String, String> customHeaders) {
        if (customHeaders == null || customHeaders.isEmpty()) {
            return;
        }
        Map<String, String> validated = AiRouteResolverService.sanitizeAndValidateCustomHeaders(customHeaders);
        for (Map.Entry<String, String> entry : validated.entrySet()) {
            reqBuilder.setHeader(entry.getKey(), entry.getValue());
        }
    }

    private static String toLegacyProxyCompat(ProxyDirective directive) {
        if (directive == null) return null;
        return directive.mode() == ProxyMode.CUSTOM ? directive.customProxyUrl() : null;
    }

    private static String buildOllamaTagsEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.isBlank()) return null;
        try {
            URI uri = URI.create(normalized);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) return null;
            int port = uri.getPort();
            String origin = port >= 0 ? (scheme + "://" + host + ":" + port) : (scheme + "://" + host);
            return origin + "/api/tags";
        } catch (Exception ignored) {
            return null;
        }
    }

    // ================= T-31 场景路由执行、单跳安全兜底与记账 =================

    private ResolvedAiRoute resolveSceneRouteOrLegacy(AiScene scene, String actionLabel) {
        if (routeResolverService != null) {
            return routeResolverService.resolve(scene)
                    .orElseThrow(() -> new IllegalStateException(
                            "尚未配置可用于「" + scene.displayName() + "」的 AI 模型，请先前往「设置 → 模型与服务」接入模型"));
        }
        if (configService == null) {
            throw new IllegalStateException("AI 配置服务未初始化，无法执行" + actionLabel);
        }
        Map<String, String> cfg = configService.getAiGatewaySettings();
        if (cfg == null || cfg.isEmpty()) {
            cfg = configService.getAiConfigs();
        }
        String baseUrl = Objects.toString(cfg.get("BASE_URL"), "").trim();
        String apiKey = Objects.toString(cfg.get("API_KEY"), "").trim();
        String model = Objects.toString(cfg.get("MODEL"), "").trim();
        boolean allowBlank = AiRouteResolverService.isBlankKeyAllowedByUrl(baseUrl);
        if (baseUrl.isEmpty() || model.isEmpty() || (apiKey.isEmpty() && !allowBlank)) {
            cfg = configService.getAiConfigs();
            baseUrl = Objects.toString(cfg.get("BASE_URL"), "").trim();
            apiKey = Objects.toString(cfg.get("API_KEY"), "").trim();
            model = Objects.toString(cfg.get("MODEL"), "").trim();
        }
        String effort = normalizeReasoningEffort(configService.getConfigValue(CONFIG_KEY_REASONING_EFFORT));
        AiProtocol proto = allowBlank && apiKey.isEmpty() ? AiProtocol.OLLAMA : AiProtocol.OPENAI_COMPAT;
        ResolvedAiTarget legacyTarget = new ResolvedAiTarget(
                "primary", "默认主力模型", proto, baseUrl, apiKey, model,
                allowBlank ? ProxyDirective.direct() : ProxyDirective.followGlobal(),
                effort, ProviderCapabilities.empty(), null, null, "CNY"
        );
        return new ResolvedAiRoute(scene, legacyTarget, null, false, false);
    }

    private AiChatResult executeChatWithSceneFallback(
            ResolvedAiRoute route,
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSeconds
    ) {
        ResolvedAiTarget primary = route.primary();
        ResolvedAiTarget fallback = route.fallback();
        boolean hasFallback = fallback != null;

        if (route.skipPrimaryToFallback() && hasFallback) {
            log.info("主模型 {} 处于短时冷却，场景 {} 直接切换健康兜底模型 {}",
                    primary.providerId(), route.scene(), fallback.providerId());
            long fbDeadline = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            return invokeAndTrackChat(route.scene(), fallback, systemPrompt, userPrompt, expectJson, timeoutSeconds, fbDeadline, true);
        }

        int primaryBudgetSec = hasFallback ? Math.max(10, (int) Math.round(timeoutSeconds * 0.7)) : timeoutSeconds;
        int totalBudgetSec = hasFallback ? (timeoutSeconds + Math.min(30, Math.max(15, (int) Math.ceil(timeoutSeconds * 0.3)))) : timeoutSeconds;
        long totalDeadlineNanos = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(totalBudgetSec);
        long primaryDeadlineNanos = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(primaryBudgetSec);

        try {
            return invokeAndTrackChat(route.scene(), primary, systemPrompt, userPrompt, expectJson, primaryBudgetSec, primaryDeadlineNanos, false);
        } catch (AiInvocationException firstErr) {
            if (!hasFallback || !firstErr.isRetryable() || Thread.currentThread().isInterrupted()) {
                throw firstErr;
            }
            int remainingSec = remainingTimeoutSeconds(totalDeadlineNanos, totalBudgetSec);
            if (remainingSec < 5) {
                log.warn("场景 {} 主路失败({})但剩余总超时预算不足({}s)，跳过兜底", route.scene(), firstErr.getErrorCode(), remainingSec);
                throw firstErr;
            }
            log.warn("场景 {} 主模型 {} 失败({})，触发单跳兜底 -> {} (model={}, 剩余预算={}s)",
                    route.scene(), primary.providerId(), firstErr.getErrorCode(), fallback.providerId(), fallback.model(), remainingSec);
            return invokeAndTrackChat(route.scene(), fallback, systemPrompt, userPrompt, expectJson, remainingSec, totalDeadlineNanos, true);
        }
    }

    private AiChatResult executeLongChatWithSceneFallback(
            ResolvedAiRoute route,
            String systemPrompt,
            String userPrompt,
            boolean expectJson
    ) {
        ResolvedAiTarget primary = route.primary();
        ResolvedAiTarget fallback = route.fallback();
        boolean hasFallback = fallback != null;

        long totalBudgetMs = Math.max(100L, longTaskTotalTimeoutMs);
        long firstTokenMs = Math.min(Math.max(50L, longTaskFirstTokenTimeoutMs), totalBudgetMs);
        long idleMs = Math.min(Math.max(50L, longTaskIdleTimeoutMs), totalBudgetMs);
        long totalDeadlineNanos = nanoClock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(totalBudgetMs);
        int totalBudgetSec = (int) Math.max(5L, (totalBudgetMs + 999L) / 1_000L);

        if (route.skipPrimaryToFallback() && hasFallback) {
            log.info("主模型 {} 处于短时冷却，长任务场景 {} 直接切换健康兜底模型 {}",
                    primary.providerId(), route.scene(), fallback.providerId());
            return invokeAndTrackLongChat(route.scene(), fallback, systemPrompt, userPrompt, expectJson,
                    totalBudgetSec, totalDeadlineNanos, firstTokenMs, idleMs, true);
        }

        boolean primaryCanStream = shouldUseStreamingForTarget(primary);
        // 流式主路通过首个有效 Token 超时（90s）快速失败并留足剩余总预算，收到首字后禁止兜底且吃满剩余 300s 总预算；
        // 非流式主路在有备用模型时按 70% 切分主路预算，确保主备共享同一个 300s 总截止时间不重置。
        long primaryDeadlineNanos = (!primaryCanStream && hasFallback)
                ? (nanoClock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(Math.max(100L, Math.round(totalBudgetMs * 0.7))))
                : totalDeadlineNanos;
        int primaryBudgetSec = (int) Math.max(5L, (TimeUnit.NANOSECONDS.toMillis(primaryDeadlineNanos - nanoClock.getAsLong()) + 999L) / 1_000L);

        try {
            return invokeAndTrackLongChat(route.scene(), primary, systemPrompt, userPrompt, expectJson,
                    primaryBudgetSec, primaryDeadlineNanos, firstTokenMs, idleMs, false);
        } catch (AiInvocationException firstErr) {
            AiChatStreamClient.RequestCancelScope cancelScope = AiChatStreamClient.RequestCancelScope.current();
            if (!hasFallback || !firstErr.isRetryable()
                    || (cancelScope != null && (cancelScope.isCancelled() || cancelScope.isShutdownAborted()))
                    || Thread.currentThread().isInterrupted()) {
                throw firstErr;
            }
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(totalDeadlineNanos - nanoClock.getAsLong());
            long minFallbackMs = Math.min(5_000L, Math.max(100L, firstTokenMs / 2L));
            if (remainingMs < minFallbackMs) {
                log.warn("长任务场景 {} 主路失败({})但剩余总超时预算不足({}ms)，跳过兜底",
                        route.scene(), firstErr.getErrorCode(), remainingMs);
                throw firstErr;
            }
            int remainingSec = (int) Math.max(1L, remainingMs / 1_000L);
            log.warn("长任务场景 {} 主模型 {} 失败({})，触发单跳兜底 -> {} (model={}, 剩余总预算={}ms)",
                    route.scene(), primary.providerId(), firstErr.getErrorCode(), fallback.providerId(), fallback.model(), remainingMs);
            return invokeAndTrackLongChat(route.scene(), fallback, systemPrompt, userPrompt, expectJson,
                    remainingSec, totalDeadlineNanos,
                    Math.min(firstTokenMs, remainingMs),
                    Math.min(idleMs, remainingMs),
                    true);
        }
    }

    private boolean shouldUseStreamingForTarget(ResolvedAiTarget target) {
        if (target == null || this.customRawJsonTransport != null) {
            return false;
        }
        if (shouldPreferResponsesEndpoint(target.baseUrl(), target.model())) {
            return false;
        }
        ProviderCapabilities caps = target.capabilities();
        return caps == null || !Boolean.FALSE.equals(caps.getSupportsStreaming());
    }

    private AiChatResult invokeAndTrackLongChat(
            AiScene scene,
            ResolvedAiTarget target,
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSec,
            long totalDeadlineNanos,
            long firstTokenTimeoutMs,
            long idleTimeoutMs,
            boolean fallbackUsed
    ) {
        long startMs = System.currentTimeMillis();
        boolean preferStream = shouldUseStreamingForTarget(target);
        try {
            AiChatResult res = sendChatCompletionInternal(
                    scene,
                    target.baseUrl(), target.apiKey(), target.model(), target.proxyDirective(),
                    target.reasoningEffort(), systemPrompt, userPrompt, expectJson,
                    timeoutSec, totalDeadlineNanos,
                    target.allowsBlankKey() || AiRouteResolverService.isBlankKeyAllowedByUrl(target.baseUrl()),
                    target.providerId(),
                    target.customHeaders(),
                    fallbackUsed,
                    preferStream,
                    firstTokenTimeoutMs,
                    idleTimeoutMs
            );
            recordHealthSuccess(target.providerId());
            recordUsageSuccess(scene, target, res, fallbackUsed);
            return res;
        } catch (AiInvocationException err) {
            long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
            if (!"CANCELLED".equals(err.getErrorCode()) && !"INTERRUPTED".equals(err.getErrorCode())) {
                recordHealthFailure(target.providerId(), err.isQuotaExhausted(), err.isRetryable(), err.getErrorCode());
            }
            recordUsageFailure(scene, target, elapsedMs, fallbackUsed, err);
            throw err;
        }
    }

    private AiChatResult invokeAndTrackChat(
            AiScene scene,
            ResolvedAiTarget target,
            String systemPrompt,
            String userPrompt,
            boolean expectJson,
            int timeoutSec,
            long deadlineNanos,
            boolean fallbackUsed
    ) {
        long startMs = System.currentTimeMillis();
        try {
            AiChatResult res = sendChatCompletionInternal(
                    scene,
                    target.baseUrl(), target.apiKey(), target.model(), target.proxyDirective(),
                    target.reasoningEffort(), systemPrompt, userPrompt, expectJson,
                    timeoutSec, deadlineNanos,
                    target.allowsBlankKey() || AiRouteResolverService.isBlankKeyAllowedByUrl(target.baseUrl()),
                    target.providerId(),
                    target.customHeaders(),
                    fallbackUsed,
                    false,
                    0L,
                    0L
            );
            recordHealthSuccess(target.providerId());
            recordUsageSuccess(scene, target, res, fallbackUsed);
            return res;
        } catch (AiInvocationException err) {
            long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
            if (!"CANCELLED".equals(err.getErrorCode()) && !"INTERRUPTED".equals(err.getErrorCode())) {
                recordHealthFailure(target.providerId(), err.isQuotaExhausted(), err.isRetryable(), err.getErrorCode());
            }
            recordUsageFailure(scene, target, elapsedMs, fallbackUsed, err);
            throw err;
        }
    }

    private AiChatResult executeVisionWithSceneFallback(
            ResolvedAiRoute route,
            String systemPrompt,
            String userPrompt,
            List<String> imageDataUrls,
            int timeoutSeconds
    ) {
        ResolvedAiTarget primary = route.primary();
        ResolvedAiTarget fallback = route.fallback();
        boolean hasFallback = fallback != null;

        if (route.skipPrimaryToFallback() && hasFallback) {
            long fbDeadline = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            return invokeAndTrackVision(route.scene(), fallback, systemPrompt, userPrompt, imageDataUrls, timeoutSeconds, fbDeadline, true);
        }

        int primaryBudgetSec = hasFallback ? Math.max(15, (int) Math.round(timeoutSeconds * 0.7)) : timeoutSeconds;
        int totalBudgetSec = hasFallback ? (timeoutSeconds + Math.min(30, Math.max(15, (int) Math.ceil(timeoutSeconds * 0.3)))) : timeoutSeconds;
        long totalDeadlineNanos = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(totalBudgetSec);
        long primaryDeadlineNanos = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(primaryBudgetSec);

        try {
            return invokeAndTrackVision(route.scene(), primary, systemPrompt, userPrompt, imageDataUrls, primaryBudgetSec, primaryDeadlineNanos, false);
        } catch (AiInvocationException firstErr) {
            if (!hasFallback || !firstErr.isRetryable() || Thread.currentThread().isInterrupted()) {
                throw firstErr;
            }
            int remainingSec = remainingTimeoutSeconds(totalDeadlineNanos, totalBudgetSec);
            if (remainingSec < 5) {
                throw firstErr;
            }
            log.warn("场景 {} 主模型识图失败({})，触发单跳兜底 -> {}",
                    route.scene(), firstErr.getErrorCode(), fallback.providerId());
            return invokeAndTrackVision(route.scene(), fallback, systemPrompt, userPrompt, imageDataUrls, remainingSec, totalDeadlineNanos, true);
        }
    }

    private AiChatResult invokeAndTrackVision(
            AiScene scene,
            ResolvedAiTarget target,
            String systemPrompt,
            String userPrompt,
            List<String> imageDataUrls,
            int timeoutSec,
            long deadlineNanos,
            boolean fallbackUsed
    ) {
        long startMs = System.currentTimeMillis();
        try {
            AiChatResult res = sendVisionCompletionWithTarget(target, systemPrompt, userPrompt, imageDataUrls, timeoutSec, deadlineNanos);
            recordHealthSuccess(target.providerId());
            recordUsageSuccess(scene, target, res, fallbackUsed);
            return res;
        } catch (AiInvocationException err) {
            long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
            recordHealthFailure(target.providerId(), err.isQuotaExhausted(), err.isRetryable(), err.getErrorCode());
            recordUsageFailure(scene, target, elapsedMs, fallbackUsed, err.getErrorCode());
            throw err;
        }
    }

    private AiChatResult executeWebSearchWithSceneFallback(
            ResolvedAiRoute route,
            String systemPrompt,
            String userPrompt,
            int timeoutSeconds
    ) {
        ResolvedAiTarget primary = route.primary();
        ResolvedAiTarget fallback = route.fallback();
        boolean hasFallback = fallback != null;

        if (route.skipPrimaryToFallback() && hasFallback) {
            long fbDeadline = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            return invokeAndTrackWebSearch(route.scene(), fallback, systemPrompt, userPrompt, timeoutSeconds, fbDeadline, true);
        }

        int primaryBudgetSec = hasFallback ? Math.max(15, (int) Math.round(timeoutSeconds * 0.7)) : timeoutSeconds;
        int totalBudgetSec = hasFallback ? (timeoutSeconds + Math.min(30, Math.max(15, (int) Math.ceil(timeoutSeconds * 0.3)))) : timeoutSeconds;
        long totalDeadlineNanos = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(totalBudgetSec);
        long primaryDeadlineNanos = nanoClock.getAsLong() + TimeUnit.SECONDS.toNanos(primaryBudgetSec);

        AiChatResult first = invokeAndTrackWebSearch(route.scene(), primary, systemPrompt, userPrompt, primaryBudgetSec, primaryDeadlineNanos, false);
        if (first.webSearchApplied() || !hasFallback || Thread.currentThread().isInterrupted()) {
            return first;
        }
        NativeWebSearchFailure f = first.webSearchFailure();
        if (!isRetryableWebSearchFailure(f)) {
            return first;
        }
        int remainingSec = remainingTimeoutSeconds(totalDeadlineNanos, totalBudgetSec);
        if (remainingSec < 5) {
            return first;
        }
        log.warn("原生联网主模型 {} 失败(status={}, kind={})，触发单跳兜底 -> {}",
                primary.providerId(), f.httpStatus(), f.failureKind(), fallback.providerId());
        return invokeAndTrackWebSearch(route.scene(), fallback, systemPrompt, userPrompt, remainingSec, totalDeadlineNanos, true);
    }

    private AiChatResult invokeAndTrackWebSearch(
            AiScene scene,
            ResolvedAiTarget target,
            String systemPrompt,
            String userPrompt,
            int timeoutSec,
            long deadlineNanos,
            boolean fallbackUsed
    ) {
        AiChatResult res = sendWebSearchCompletionWithDirective(
                target.baseUrl(), target.apiKey(), target.model(), target.proxyDirective(),
                target.reasoningEffort(), systemPrompt, userPrompt, timeoutSec, deadlineNanos,
                target.allowsBlankKey(), target.customHeaders()
        );
        if (res.webSearchApplied()) {
            recordHealthSuccess(target.providerId());
            recordUsageSuccess(scene, target, res, fallbackUsed);
        } else {
            NativeWebSearchFailure f = res.webSearchFailure();
            String errCode = classifyWebSearchFailureCode(f);
            boolean quota = f != null && f.httpStatus() == 402;
            boolean retryable = isRetryableWebSearchFailure(f);
            recordHealthFailure(target.providerId(), quota, retryable, errCode);
            recordUsageFailure(scene, target, res.elapsedMs(), fallbackUsed, errCode);
        }
        return res;
    }

    private void recordHealthSuccess(String providerId) {
        if (healthTracker != null && providerId != null) {
            healthTracker.recordSuccess(providerId);
        }
    }

    private void recordHealthFailure(String providerId, boolean quotaExhausted, boolean retryable, String errorCode) {
        if (healthTracker == null || providerId == null) return;
        if (quotaExhausted) {
            healthTracker.recordQuotaExhausted(providerId, errorCode);
        } else if (retryable) {
            healthTracker.recordRetryableFailure(providerId, errorCode);
        }
    }

    private void recordUsageSuccess(AiScene scene, ResolvedAiTarget target, AiChatResult res, boolean fallbackUsed) {
        if (tokenUsageService == null || res == null) return;
        boolean usageKnown = res.totalTokens() >= 0 || res.promptTokens() >= 0 || res.completionTokens() >= 0;
        tokenUsageService.record(new UsageRecordEvent(
                scene,
                target.providerId(),
                target.providerName(),
                firstNonBlank(res.modelUsed(), target.model()),
                res.promptTokens(),
                res.completionTokens(),
                res.cachedTokens(),
                res.totalTokens(),
                usageKnown,
                target.inputPricePer1m(),
                target.outputPricePer1m(),
                target.isFreeOrLocal(),
                target.currency(),
                res.elapsedMs(),
                true,
                fallbackUsed,
                null,
                null
        ));
    }

    private void recordUsageFailure(AiScene scene, ResolvedAiTarget target, long elapsedMs, boolean fallbackUsed, AiInvocationException err) {
        if (tokenUsageService == null) return;
        boolean known = err != null && err.isUsageKnown();
        int prompt = known ? err.getPromptTokens() : 0;
        int completion = known ? err.getCompletionTokens() : 0;
        int cached = known ? err.getCachedTokens() : 0;
        int total = known ? err.getTotalTokens() : 0;
        String errorCode = err != null ? err.getErrorCode() : "ERROR";
        tokenUsageService.record(new UsageRecordEvent(
                scene,
                target.providerId(),
                target.providerName(),
                target.model(),
                prompt,
                completion,
                cached,
                total,
                known,
                target.inputPricePer1m(),
                target.outputPricePer1m(),
                target.isFreeOrLocal(),
                target.currency(),
                elapsedMs,
                false,
                fallbackUsed,
                errorCode,
                null
        ));
    }

    private void recordUsageFailure(AiScene scene, ResolvedAiTarget target, long elapsedMs, boolean fallbackUsed, String errorCode) {
        if (tokenUsageService == null) return;
        tokenUsageService.record(new UsageRecordEvent(
                scene,
                target.providerId(),
                target.providerName(),
                target.model(),
                0,
                0,
                0,
                0,
                false,
                target.inputPricePer1m(),
                target.outputPricePer1m(),
                target.isFreeOrLocal(),
                target.currency(),
                elapsedMs,
                false,
                fallbackUsed,
                errorCode,
                null
        ));
    }

    static boolean isRetryableHttpStatus(int status) {
        return status == 429 || status == 402 || status == 502 || status == 503 || status == 504;
    }

    private static boolean isRetryableWebSearchFailure(NativeWebSearchFailure f) {
        if (f == null) return false;
        if (NativeWebSearchFailure.KIND_HTTP_ERROR.equals(f.failureKind())) {
            return isRetryableHttpStatus(f.httpStatus());
        }
        return NativeWebSearchFailure.KIND_TIMEOUT.equals(f.failureKind())
                || NativeWebSearchFailure.KIND_NETWORK_ERROR.equals(f.failureKind());
    }

    private static String classifyWebSearchFailureCode(NativeWebSearchFailure f) {
        if (f == null) return "WEB_SEARCH_UNAVAILABLE";
        if (NativeWebSearchFailure.KIND_HTTP_ERROR.equals(f.failureKind()) && f.httpStatus() > 0) {
            return "HTTP_" + f.httpStatus();
        }
        return f.failureKind() != null ? f.failureKind() : "WEB_SEARCH_FAILED";
    }

    private static AiInvocationException buildHttpInvocationException(
            int status,
            String rawBody,
            String apiKey,
            String providerId,
            String model,
            String prefix
    ) {
        return buildHttpInvocationException(status, rawBody, apiKey, Map.of(), providerId, model, prefix);
    }

    private static AiInvocationException buildHttpInvocationException(
            int status,
            String rawBody,
            String apiKey,
            Map<String, String> customHeaders,
            String providerId,
            String model,
            String prefix
    ) {
        boolean retryable = isRetryableHttpStatus(status);
        boolean quota = (status == 402);
        String sanitized = sanitizeDiagnosticText(rawBody, apiKey, customHeaders, 360);
        return new AiInvocationException(
                status,
                "HTTP_" + status,
                retryable,
                quota,
                providerId,
                model,
                prefix + "，状态码: " + status + ", 详情: " + sanitized,
                null
        );
    }

    private static AiInvocationException classifyExceptionToInvocation(
            Exception e,
            String apiKey,
            String providerId,
            String model,
            String prefix
    ) {
        return classifyExceptionToInvocation(e, apiKey, Map.of(), providerId, model, prefix);
    }

    private static AiInvocationException classifyExceptionToInvocation(
            Exception e,
            String apiKey,
            Map<String, String> customHeaders,
            String providerId,
            String model,
            String prefix
    ) {
        if (e instanceof AiInvocationException aie) {
            return aie;
        }
        AiChatStreamClient.RequestCancelScope cancelScope = AiChatStreamClient.RequestCancelScope.current();
        if (cancelScope != null && cancelScope.isShutdownAborted() && !cancelScope.isCancelled()) {
            return new AiInvocationException(-1, "INTERRUPTED", false, false, providerId, model,
                    prefix + "：服务正在关闭，请求已中断", e);
        }
        if (e instanceof CancellationException || (cancelScope != null && cancelScope.isCancelled())) {
            return new AiInvocationException(-1, "CANCELLED", false, false, providerId, model,
                    "用户已取消", e);
        }
        boolean interrupted = (e instanceof InterruptedException) || Thread.currentThread().isInterrupted();
        if (interrupted) {
            return new AiInvocationException(-1, "INTERRUPTED", false, false, providerId, model,
                    prefix + "：请求已中断", e);
        }
        if (hasCauseOfType(e, HttpTimeoutException.class, SocketTimeoutException.class, TimeoutException.class)) {
            return new AiInvocationException(-1, "TIMEOUT", true, false, providerId, model,
                    prefix + "：请求超时（" + sanitizeDiagnosticText(e.getMessage(), apiKey, customHeaders, 180) + "）", e);
        }
        if (hasCauseOfType(e, UnknownHostException.class, ConnectException.class, NoRouteToHostException.class,
                SSLHandshakeException.class, IOException.class)) {
            return new AiInvocationException(-1, "NETWORK_ERROR", true, false, providerId, model,
                    prefix + "：网络连接失败（" + sanitizeDiagnosticText(e.getMessage(), apiKey, customHeaders, 180) + "）", e);
        }
        return new AiInvocationException(-1, "UNKNOWN", false, false, providerId, model,
                prefix + "：" + sanitizeDiagnosticText(e.getMessage(), apiKey, customHeaders, 240), e);
    }

    public record GatewayConfig(String baseUrl, String apiKey, String model) {
        @Override
        public String toString() { return "GatewayConfig[baseUrl=" + baseUrl + ", model=" + model + "]"; }
    }

    public GatewayConfig resolveGateway(String overrideBaseUrl, String overrideApiKey, String overrideModel) {
        return resolveGateway(configService.getAiGatewaySettings(), overrideBaseUrl, overrideApiKey, overrideModel);
    }

    public static GatewayConfig resolveGateway(Map<String, String> saved, String overrideBaseUrl,
                                               String overrideApiKey, String overrideModel) {
        String savedUrl = saved.get("BASE_URL");
        String savedKey = Objects.toString(saved.get("API_KEY"), "").trim();
        String baseUrl = normalizeBaseUrl(overrideBaseUrl != null ? overrideBaseUrl : savedUrl);
        if (baseUrl.isBlank()) throw new IllegalArgumentException("请先填写 API Base URL");
        gatewayOrigin(baseUrl);
        boolean sameOrigin = sameGatewayOrigin(baseUrl, savedUrl);
        String rawOverrideKey = Objects.toString(overrideApiKey, "").trim();
        String apiKey;
        if (rawOverrideKey.isEmpty() || AiRouteResolverService.isMaskedSentinel(rawOverrideKey, savedKey)) {
            apiKey = sameOrigin ? savedKey : "";
        } else {
            apiKey = rawOverrideKey;
        }
        if (apiKey.isEmpty() && !AiRouteResolverService.isBlankKeyAllowedByUrl(baseUrl)) {
            throw new IllegalArgumentException("请填写当前网关的 API Key");
        }
        String model = firstNonBlank(overrideModel, sameOrigin ? saved.get("MODEL") : null);
        return new GatewayConfig(baseUrl, apiKey, model == null ? "" : model.trim());
    }

    public static void validateGatewayBaseUrl(String baseUrl) {
        gatewayOrigin(baseUrl);
    }

    public static boolean sameGatewayOrigin(String first, String second) {
        if (first == null || second == null || first.isBlank() || second.isBlank()) return false;
        try {
            return gatewayOrigin(first).equals(gatewayOrigin(second));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static String gatewayOrigin(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl.trim());
            String scheme = Objects.toString(uri.getScheme(), "").toLowerCase(Locale.ROOT);
            if (("http".equals(scheme) || "https".equals(scheme)) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null) {
                int port = uri.getPort() >= 0 ? uri.getPort() : "https".equals(scheme) ? 443 : 80;
                return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port;
            }
        } catch (IllegalArgumentException ignored) {
            // 无效地址由调用方显示统一提示。
        }
        throw new IllegalArgumentException("API Base URL 必须是有效的 HTTP 或 HTTPS 网关地址");
    }

    private static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null) return "";
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static boolean hasApiVersionPath(String normalizedBaseUrl) {
        if (normalizedBaseUrl == null || normalizedBaseUrl.isBlank()) return false;
        String path = "";
        try {
            String p = URI.create(normalizedBaseUrl).getPath();
            path = p != null ? p : "";
        } catch (IllegalArgumentException ignore) {
            int schemeIdx = normalizedBaseUrl.indexOf("://");
            int pathStart = schemeIdx >= 0 ? normalizedBaseUrl.indexOf('/', schemeIdx + 3) : normalizedBaseUrl.indexOf('/');
            path = pathStart >= 0 ? normalizedBaseUrl.substring(pathStart) : "";
        }
        return !path.isBlank() && API_VERSION_SEGMENT_PATTERN.matcher(path).find();
    }

    public static String buildModelsEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/models")) {
            return normalized;
        }
        if (normalized.endsWith("/chat/completions")) {
            return normalized.substring(0, normalized.length() - "/chat/completions".length()) + "/models";
        }
        if (normalized.endsWith("/responses")) {
            return normalized.substring(0, normalized.length() - "/responses".length()) + "/models";
        }
        if (hasApiVersionPath(normalized)) {
            return normalized + "/models";
        }
        return normalized + "/v1/models";
    }

    /**
     * 规范化推理/思考强度档位（auto/空白 返回 null，表示不显式传参沿用网关默认）。
     */
    public static String normalizeReasoningEffort(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if ("auto".equals(lower) || "default".equals(lower)) return null;
        return SUPPORTED_REASONING_EFFORTS.contains(lower) ? lower : null;
    }

    /**
     * 解析 OpenAI 标准 (/v1/models -> data[]) 与 Ollama Bridge (models[]) 模型列表响应。
     */
    public static List<Map<String, String>> parseModelsResponse(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) return List.of();
        String trimmed = rawBody.trim();
        Map<String, Map<String, String>> dedup = new LinkedHashMap<>();

        if (trimmed.startsWith("[")) {
            JSONArray arr = new JSONArray(trimmed);
            for (int i = 0; i < arr.length(); i++) {
                addModelEntry(dedup, arr.opt(i));
            }
        } else {
            JSONObject root = new JSONObject(trimmed);
            JSONArray data = root.optJSONArray("data");
            if (data != null) {
                for (int i = 0; i < data.length(); i++) {
                    addModelEntry(dedup, data.opt(i));
                }
            }
            JSONArray models = root.optJSONArray("models");
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    addModelEntry(dedup, models.opt(i));
                }
            }
        }

        List<Map<String, String>> list = new ArrayList<>(dedup.values());
        list.sort(Comparator.comparing(m -> m.getOrDefault("id", "").toLowerCase(Locale.ROOT)));
        return list;
    }

    private static void addModelEntry(Map<String, Map<String, String>> dedup, Object item) {
        if (item instanceof String s && !s.isBlank()) {
            String id = s.trim();
            dedup.putIfAbsent(id, Map.of("id", id, "ownedBy", ""));
        } else if (item instanceof JSONObject obj) {
            String id = firstNonBlank(obj.optString("id", null), obj.optString("name", null));
            if (id != null && !id.isBlank()) {
                String owner = obj.optString("owned_by", obj.optString("provider", "")).trim();
                dedup.putIfAbsent(id, Map.of("id", id, "ownedBy", owner));
            }
        }
    }

    public static String buildChatCompletionsEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/chat/completions")) {
            return normalized;
        }
        if (normalized.endsWith("/responses")) {
            return normalized.substring(0, normalized.length() - "/responses".length()) + "/chat/completions";
        }
        if (hasApiVersionPath(normalized)) {
            return normalized + "/chat/completions";
        }
        return normalized + "/v1/chat/completions";
    }

    public static String buildResponsesEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/responses")) {
            return normalized;
        }
        if (normalized.endsWith("/chat/completions")) {
            return normalized.substring(0, normalized.length() - "/chat/completions".length()) + "/responses";
        }
        if (hasApiVersionPath(normalized)) {
            return normalized + "/responses";
        }
        return normalized + "/v1/responses";
    }

    private static boolean isResponsesEndpoint(String endpoint) {
        return endpoint != null && endpoint.endsWith("/responses");
    }

    private static boolean shouldPreferResponsesEndpoint(String baseUrl, String model) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/responses")) return true;
        if (normalized.endsWith("/chat/completions")) return false;
        if (model == null) return false;
        String m = model.toLowerCase(Locale.ROOT);
        return m.contains("codex");
    }

    public static boolean isRestrictedParameterModel(String model) {
        if (model == null) return false;
        String m = model.toLowerCase(Locale.ROOT);
        return m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4")
                || m.contains("/o1") || m.contains("/o3") || m.contains("/o4")
                || m.contains("gpt-5") || m.contains("codex") || m.contains("reasoner")
                || m.contains("deepseek-r1")
                || m.startsWith("qwq") || m.contains("/qwq") || m.contains("-qwq")
                || m.startsWith("qvq") || m.contains("/qvq") || m.contains("-qvq")
                || m.contains("glm-z1")
                || m.contains("hunyuan-t1")
                || m.contains("thinking");
    }

    public static boolean isParameterCompatibilityError(String body) {
        if (body == null) return false;
        String s = body.toLowerCase(Locale.ROOT);
        return s.contains("temperature")
                || s.contains("response_format")
                || s.contains("json_object")
                || s.contains("reasoning_effort")
                || s.contains("reasoning")
                || s.contains("effort")
                || s.contains("stream_options")
                || s.contains("include_usage")
                || s.contains("unsupported")
                || s.contains("unknown parameter")
                || s.contains("invalid parameter")
                || s.contains("unrecognized request argument")
                || s.contains("extra inputs are not permitted")
                || s.contains("not supported")
                || s.contains("不支持")
                || s.contains("无效参数")
                || s.contains("参数无效")
                || s.contains("参数错误")
                || s.contains("参数有误")
                || s.contains("非法参数")
                || s.contains("参数非法")
                || s.contains("未知参数")
                || s.contains("不允许的参数")
                || ZHIPU_PARAM_ERROR_CODE_PATTERN.matcher(body).find();
    }

    static boolean isStreamOptionsError(String body) {
        if (body == null) return false;
        String s = body.toLowerCase(Locale.ROOT);
        return s.contains("stream_options") || s.contains("include_usage");
    }

    static boolean isStreamingUnsupportedError(String body) {
        if (body == null) return false;
        String s = body.toLowerCase(Locale.ROOT);
        if (isStreamOptionsError(body)) return false;
        return s.contains("stream")
                && (s.contains("unsupported") || s.contains("not support") || s.contains("invalid")
                || s.contains("must be false") || s.contains("not allowed")
                || s.contains("不支持") || s.contains("不允许") || s.contains("无效"));
    }

    static boolean isReasoningEffortError(String body) {
        if (body == null) return false;
        String s = body.toLowerCase(Locale.ROOT);
        return s.contains("reasoning_effort")
                || s.contains("reasoning.effort")
                || ((s.contains("reasoning") || s.contains("effort"))
                && (s.contains("invalid") || s.contains("unsupported") || s.contains("not support")
                || s.contains("unknown") || s.contains("not permitted") || s.contains("must be one of")
                || s.contains("minimal") || s.contains("none")
                || s.contains("不支持") || s.contains("无效") || s.contains("非法") || s.contains("不允许")));
    }

    static boolean isResponseFormatError(String body) {
        if (body == null) return false;
        String s = body.toLowerCase(Locale.ROOT);
        return s.contains("response_format") || s.contains("json_object");
    }

    static boolean isTemperatureError(String body) {
        if (body == null) return false;
        return body.toLowerCase(Locale.ROOT).contains("temperature");
    }

    private static boolean shouldTryFallbackEndpoint(int status, String body) {
        if (status == 404 || status == 405 || status == 501) return true;
        if (status != 400 && status != 422) return false;
        if (body == null) return false;
        String s = body.toLowerCase(Locale.ROOT);
        return s.contains("/responses")
                || s.contains("responses api")
                || s.contains("not a chat model")
                || s.contains("chat/completions")
                || s.contains("reasoning.summary")
                || (s.contains("reasoning") && s.contains("unsupported_value"))
                || s.contains("only supported in v1/responses");
    }

    private static String shortEndpointMode(String endpoint) {
        if (endpoint == null) return "-";
        if (endpoint.endsWith("/responses")) return "/responses";
        if (endpoint.endsWith("/text-generation/generation")) return "/dashscope-native";
        return "/chat/completions";
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        return (b != null && !b.isBlank()) ? b.trim() : null;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }

    private static String summarizeError(String raw) {
        if (raw == null || raw.isBlank()) return "未知网络或服务异常";
        return truncate(raw.replaceAll("\\s+", " ").trim(), 220);
    }

    // ================= 合并的 AI 配置管理方法 =================

    private void lockAiWrites() {
        aiMapper.update(null, new UpdateWrapper<AiEntity>().setSql("id = id").apply("1 = 0"));
    }

    private AiEntity findLatestAiConfig() {
        var list = aiMapper.selectList(null);
        return (list == null || list.isEmpty()) ? null : list.get(list.size() - 1);
    }

    public AiEntity getAiConfig() {
        AiEntity aiEntity = findLatestAiConfig();
        if (aiEntity != null) {
            return aiEntity;
        }
        return ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::lockAiWrites,
                () -> {
                    AiEntity existing = findLatestAiConfig();
                    if (existing != null) {
                        return existing;
                    }
                    return createDefaultConfig();
                }
        );
    }

    @Transactional(readOnly = true)
    public java.util.List<AiEntity> getAllAiConfigs() {
        return aiMapper.selectList(null);
    }

    @Transactional(readOnly = true)
    public AiEntity getAiConfigById(Long id) {
        return aiMapper.selectById(id);
    }

    public AiEntity saveOrUpdateAiConfig(String introduce, String prompt) {
        return ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::lockAiWrites,
                () -> {
                    AiEntity aiEntity = findLatestAiConfig();

                    if (aiEntity == null) {
                        aiEntity = new AiEntity();
                        aiEntity.setIntroduce(introduce != null ? introduce : "");
                        aiEntity.setPrompt(prompt != null ? prompt : "");
                        aiEntity.setCreatedAt(java.time.LocalDateTime.now());
                        aiEntity.setUpdatedAt(java.time.LocalDateTime.now());
                        aiMapper.insert(aiEntity);
                        log.info("创建新的AI配置，ID: {}", aiEntity.getId());
                    } else {
                        AiEntity patch = new AiEntity();
                        patch.setId(aiEntity.getId());
                        patch.setIntroduce(introduce);
                        patch.setPrompt(prompt);
                        patch.setUpdatedAt(LocalDateTime.now());
                        aiMapper.updateById(patch);
                        if (introduce != null) aiEntity.setIntroduce(introduce);
                        if (prompt != null) aiEntity.setPrompt(prompt);
                        aiEntity.setUpdatedAt(patch.getUpdatedAt());
                        log.info("更新AI配置，ID: {}", aiEntity.getId());
                    }

                    return aiEntity;
                }
        );
    }

    public boolean deleteAiConfig(Long id) {
        return ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::lockAiWrites,
                () -> {
                    int result = aiMapper.deleteById(id);
                    if (result > 0) {
                        log.info("删除AI配置成功，ID: {}", id);
                        return true;
                    }
                    return false;
                }
        );
    }

    protected AiEntity createDefaultConfig() {
        AiEntity aiEntity = new AiEntity();
        aiEntity.setIntroduce("请在此填写您的技能介绍");
        aiEntity.setPrompt("请在此填写AI提示词模板");
        aiEntity.setCreatedAt(java.time.LocalDateTime.now());
        aiEntity.setUpdatedAt(java.time.LocalDateTime.now());
        aiMapper.insert(aiEntity);
        log.info("创建默认AI配置，ID: {}", aiEntity.getId());
        return aiEntity;
    }
}
