package com.zeqi.application.service;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 后端内部 `/chat/completions` SSE 流式聚合与主动取消协作者。
 * <p>
 * 核心保障：
 * 1. 三层超时（首个有效 Token 超时 / 生成期间空闲超时 / 统一总截止时间），忽略 SSE `: keep-alive` 与空 delta；
 * 2. 兼容网关直接返回 HTTP 200 普通 JSON（原地读取解析，绝不重复发送第二次请求）；
 * 3. 分离 `reasoning_content` 与 `content`，在 `finish_reason` 后继续读取末尾 `usage`（含空 `choices` 块与 `cachedTokens`）；
 * 4. 吐出首个有效思考/正文后断流或超时直接标为不可兜底异常，严禁切备用模型或流入 JSON 修复造成重复扣费；
 * 5. 通过按任务隔离的 {@link RequestCancelScope} 直接关闭在途响应流与 Future，无需粗暴 `Thread.interrupt()` 误伤写库或复用线程。
 */
public final class AiChatStreamClient {

    private static final int MAX_ERROR_BODY_BYTES = 64 * 1024;
    private static final int MAX_INPLACE_JSON_BYTES = 4 * 1024 * 1024;

    private static final ScheduledExecutorService STREAM_WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ai-stream-watchdog");
        t.setDaemon(true);
        return t;
    });

    /**
     * 按任务隔离的请求级取消作用域（经 ThreadLocal 绑定，不跨层污染业务方法签名，也不误伤写库事务或复用工作线程）。
     */
    public static final class RequestCancelScope {
        private static final ThreadLocal<RequestCancelScope> CURRENT = new ThreadLocal<>();

        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean shutdownAborted = new AtomicBoolean(false);
        private final AtomicReference<Runnable> activeAbort = new AtomicReference<>();

        public boolean isCancelled() {
            return cancelled.get();
        }

        public boolean isShutdownAborted() {
            return shutdownAborted.get();
        }

        /** 用户主动取消当前任务正在进行的远程请求或流式读取（幂等）。 */
        public void cancel() {
            cancelled.set(true);
            runAbortOnce();
        }

        /** 应用关停时仅立即断开在途流防止停机阻塞，绝不置为用户主动取消。 */
        public void abortForShutdown() {
            shutdownAborted.set(true);
            runAbortOnce();
        }

        private void runAbortOnce() {
            Runnable abort = activeAbort.getAndSet(null);
            if (abort != null) {
                try {
                    abort.run();
                } catch (Exception ignore) {
                }
            }
        }

        /** 将作用域绑定到当前执行线程，退出 try-with-resources 时自动还原并卸载。 */
        public AutoCloseable bindToCurrentThread() {
            RequestCancelScope previous = CURRENT.get();
            CURRENT.set(this);
            return () -> {
                activeAbort.set(null);
                if (previous != null) {
                    CURRENT.set(previous);
                } else {
                    CURRENT.remove();
                }
            };
        }

        public static RequestCancelScope current() {
            return CURRENT.get();
        }

        void registerAbort(Runnable abort) {
            activeAbort.set(abort);
            if (cancelled.get() || shutdownAborted.get()) {
                runAbortOnce();
            }
        }

        void clearAbort(Runnable abort) {
            activeAbort.compareAndSet(abort, null);
        }
    }

    public enum TimeoutKind {
        FIRST_TOKEN,
        IDLE,
        TOTAL
    }

    public enum OutcomeKind {
        STREAM_SUCCESS,
        INPLACE_JSON_SUCCESS,
        HTTP_ERROR,
        STREAM_ERROR_EVENT,
        OUTPUT_TRUNCATED,
        CONTENT_FILTERED,
        TIMEOUT,
        STREAM_INTERRUPTED,
        NETWORK_ERROR,
        CANCELLED,
        INTERRUPTED,
        EMPTY_RESPONSE
    }

    public record RawToolCall(String id, String name, String arguments) {}

    public record StreamExecutionOutcome(
            OutcomeKind kind,
            int httpStatus,
            String rawBody,
            String content,
            String modelUsed,
            String requestId,
            long created,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            int cachedTokens,
            boolean usageKnown,
            long firstTokenMs,
            long firstContentMs,
            int reasoningChars,
            long elapsedMs,
            String finishReason,
            boolean receivedMeaningfulDelta,
            TimeoutKind timeoutKind,
            int sseErrorStatus,
            String sseErrorCode,
            String errorMessage,
            Throwable cause,
            List<RawToolCall> toolCalls
    ) {
        public StreamExecutionOutcome(
                OutcomeKind kind, int httpStatus, String rawBody, String content, String modelUsed,
                String requestId, long created, int promptTokens, int completionTokens, int totalTokens,
                int cachedTokens, boolean usageKnown, long firstTokenMs, long firstContentMs, int reasoningChars,
                long elapsedMs, String finishReason, boolean receivedMeaningfulDelta, TimeoutKind timeoutKind,
                int sseErrorStatus, String sseErrorCode, String errorMessage, Throwable cause
        ) {
            this(kind, httpStatus, rawBody, content, modelUsed, requestId, created, promptTokens,
                    completionTokens, totalTokens, cachedTokens, usageKnown, firstTokenMs, firstContentMs,
                    reasoningChars, elapsedMs, finishReason, receivedMeaningfulDelta, timeoutKind,
                    sseErrorStatus, sseErrorCode, errorMessage, cause, List.of());
        }

        static StreamExecutionOutcome httpError(int status, String body, long elapsedMs) {
            return new StreamExecutionOutcome(
                    OutcomeKind.HTTP_ERROR, status, body, "", "", "", 0L,
                    -1, -1, -1, 0, false, -1L, -1L, 0, elapsedMs, "",
                    false, null, -1, "", "", null, List.of()
            );
        }

        static StreamExecutionOutcome inPlaceJson(int status, String body, long elapsedMs) {
            return new StreamExecutionOutcome(
                    OutcomeKind.INPLACE_JSON_SUCCESS, status, body, "", "", "", 0L,
                    -1, -1, -1, 0, false, -1L, -1L, 0, elapsedMs, "",
                    true, null, -1, "", "", null, List.of()
            );
        }

        static StreamExecutionOutcome failure(
                OutcomeKind kind,
                int httpStatus,
                long firstTokenMs,
                long firstContentMs,
                int reasoningChars,
                long elapsedMs,
                String finishReason,
                boolean receivedMeaningfulDelta,
                TimeoutKind timeoutKind,
                String errorMessage,
                Throwable cause
        ) {
            return failureWithUsage(kind, httpStatus, -1, -1, -1, 0, false,
                    firstTokenMs, firstContentMs, reasoningChars, elapsedMs, finishReason,
                    receivedMeaningfulDelta, timeoutKind, -1, "", errorMessage, cause);
        }

        static StreamExecutionOutcome failureWithUsage(
                OutcomeKind kind,
                int httpStatus,
                int promptTokens,
                int completionTokens,
                int totalTokens,
                int cachedTokens,
                boolean usageKnown,
                long firstTokenMs,
                long firstContentMs,
                int reasoningChars,
                long elapsedMs,
                String finishReason,
                boolean receivedMeaningfulDelta,
                TimeoutKind timeoutKind,
                int sseErrorStatus,
                String sseErrorCode,
                String errorMessage,
                Throwable cause
        ) {
            return new StreamExecutionOutcome(
                    kind, httpStatus, "", "", "", "", 0L,
                    promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                    firstTokenMs, firstContentMs, reasoningChars, elapsedMs,
                    finishReason != null ? finishReason : "",
                    receivedMeaningfulDelta, timeoutKind, sseErrorStatus,
                    sseErrorCode != null ? sseErrorCode : "",
                    errorMessage != null ? errorMessage : "", cause
            );
        }
    }

    private AiChatStreamClient() {}

    /**
     * 执行 `/chat/completions` 流式请求并聚合为单次结果（兼容 HTTP 200 非 SSE 普通 JSON 原地解析）。
     */
    static StreamExecutionOutcome execute(
            HttpClient client,
            String endpoint,
            String apiKey,
            Map<String, String> customHeaders,
            JSONObject payload,
            long totalDeadlineNanos,
            long firstTokenTimeoutMs,
            long idleTimeoutMs,
            LongSupplier nanoClock,
            RequestCancelScope cancelScope
    ) {
        return execute(client, endpoint, apiKey, customHeaders, payload, totalDeadlineNanos,
                firstTokenTimeoutMs, idleTimeoutMs, nanoClock, cancelScope, null);
    }

    static StreamExecutionOutcome execute(
            HttpClient client,
            String endpoint,
            String apiKey,
            Map<String, String> customHeaders,
            JSONObject payload,
            long totalDeadlineNanos,
            long firstTokenTimeoutMs,
            long idleTimeoutMs,
            LongSupplier nanoClock,
            RequestCancelScope cancelScope,
            Consumer<String> onContentDelta
    ) {
        LongSupplier clock = nanoClock != null ? nanoClock : System::nanoTime;
        long attemptStartNanos = clock.getAsLong();
        long startWallMs = System.currentTimeMillis();

        if (cancelScope != null && cancelScope.isCancelled()) {
            return StreamExecutionOutcome.failure(OutcomeKind.CANCELLED, -1, -1L, -1L, 0, 1L,
                    "", false, null, "用户已取消", null);
        }
        if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
            return StreamExecutionOutcome.failure(OutcomeKind.INTERRUPTED, -1, -1L, -1L, 0, 1L,
                    "", false, null, "模型请求已中断", null);
        }

        long remainingTotalMs = TimeUnit.NANOSECONDS.toMillis(totalDeadlineNanos - attemptStartNanos);
        if (remainingTotalMs < 1_000L && remainingTotalMs <= 0L) {
            return StreamExecutionOutcome.failure(OutcomeKind.TIMEOUT, -1, -1L, -1L, 0, 1L,
                    "", false, TimeoutKind.TOTAL, "AI 请求剩余总超时预算不足", null);
        }
        long effectiveFirstTokenMs = Math.max(50L, firstTokenTimeoutMs);
        long effectiveIdleMs = Math.max(50L, idleTimeoutMs);
        long headerWaitMs = Math.max(1L, Math.min(remainingTotalMs, effectiveFirstTokenMs));

        URI uri = URI.create(endpoint);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMillis(Math.max(50L, remainingTotalMs)))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream, application/json");
        AiService.applyAuthHeadersForStream(reqBuilder, apiKey);
        AiService.applyCustomHeadersForStream(reqBuilder, customHeaders);
        HttpRequest request = reqBuilder
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();

        CompletableFuture<HttpResponse<InputStream>> future =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());

        AtomicReference<InputStream> activeStreamRef = new AtomicReference<>();
        Runnable abortAction = () -> {
            future.cancel(true);
            closeQuietly(activeStreamRef.getAndSet(null));
        };
        if (cancelScope != null) {
            cancelScope.registerAbort(abortAction);
        }

        HttpResponse<InputStream> response;
        try {
            response = future.get(headerWaitMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            future.cancel(true);
            long elapsed = Math.max(1L, System.currentTimeMillis() - startWallMs);
            boolean totalHit = clock.getAsLong() >= totalDeadlineNanos || remainingTotalMs <= effectiveFirstTokenMs;
            TimeoutKind kind = totalHit ? TimeoutKind.TOTAL : TimeoutKind.FIRST_TOKEN;
            String msg = kind == TimeoutKind.TOTAL
                    ? "AI 流式请求超过总预算(" + remainingTotalMs + "ms)"
                    : "等待 AI 首个有效响应超时(" + effectiveFirstTokenMs + "ms)";
            return StreamExecutionOutcome.failure(OutcomeKind.TIMEOUT, -1, -1L, -1L, 0, elapsed,
                    "", false, kind, msg, te);
        } catch (InterruptedException ie) {
            future.cancel(true);
            long elapsed = Math.max(1L, System.currentTimeMillis() - startWallMs);
            if (cancelScope != null && cancelScope.isCancelled()) {
                return StreamExecutionOutcome.failure(OutcomeKind.CANCELLED, -1, -1L, -1L, 0, elapsed,
                        "", false, null, "用户已取消", ie);
            }
            Thread.currentThread().interrupt();
            return StreamExecutionOutcome.failure(OutcomeKind.INTERRUPTED, -1, -1L, -1L, 0, elapsed,
                    "", false, null, "AI 请求已中断", ie);
        } catch (ExecutionException ee) {
            long elapsed = Math.max(1L, System.currentTimeMillis() - startWallMs);
            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
            if (cancelScope != null && cancelScope.isCancelled()) {
                return StreamExecutionOutcome.failure(OutcomeKind.CANCELLED, -1, -1L, -1L, 0, elapsed,
                        "", false, null, "用户已取消", cause);
            }
            if (cancelScope != null && cancelScope.isShutdownAborted()) {
                return StreamExecutionOutcome.failure(OutcomeKind.INTERRUPTED, -1, -1L, -1L, 0, elapsed,
                        "", false, null, "服务正在关闭，请求已中断", cause);
            }
            if (cause instanceof java.net.http.HttpTimeoutException || cause instanceof java.net.SocketTimeoutException) {
                boolean totalHit = clock.getAsLong() >= totalDeadlineNanos;
                TimeoutKind kind = totalHit ? TimeoutKind.TOTAL : TimeoutKind.FIRST_TOKEN;
                return StreamExecutionOutcome.failure(OutcomeKind.TIMEOUT, -1, -1L, -1L, 0, elapsed,
                        "", false, kind, cause.getMessage(), cause);
            }
            return StreamExecutionOutcome.failure(OutcomeKind.NETWORK_ERROR, -1, -1L, -1L, 0, elapsed,
                    "", false, null, cause.getMessage(), cause);
        } catch (java.util.concurrent.CancellationException ce) {
            long elapsed = Math.max(1L, System.currentTimeMillis() - startWallMs);
            if (cancelScope != null && cancelScope.isCancelled()) {
                return StreamExecutionOutcome.failure(OutcomeKind.CANCELLED, -1, -1L, -1L, 0, elapsed,
                        "", false, null, "用户已取消", ce);
            }
            return StreamExecutionOutcome.failure(OutcomeKind.INTERRUPTED, -1, -1L, -1L, 0, elapsed,
                    "", false, null, "AI 请求已中断", ce);
        }

        int statusCode = response.statusCode();
        InputStream rawStream = response.body();
        activeStreamRef.set(rawStream);
        // 若在 sendAsync 返回和 activeStreamRef 赋值之间刚好被取消或停机，立即关闭
        if (cancelScope != null && cancelScope.isCancelled()) {
            closeQuietly(activeStreamRef.getAndSet(null));
            cancelScope.clearAbort(abortAction);
            return StreamExecutionOutcome.failure(OutcomeKind.CANCELLED, statusCode, -1L, -1L, 0,
                    Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null, "用户已取消", null);
        }
        if (cancelScope != null && cancelScope.isShutdownAborted()) {
            closeQuietly(activeStreamRef.getAndSet(null));
            cancelScope.clearAbort(abortAction);
            return StreamExecutionOutcome.failure(OutcomeKind.INTERRUPTED, statusCode, -1L, -1L, 0,
                    Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null, "服务正在关闭，请求已中断", null);
        }

        String contentType = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
        try {
            if (statusCode != 200) {
                String errBody = readBoundedString(rawStream, activeStreamRef, MAX_ERROR_BODY_BYTES,
                        totalDeadlineNanos, clock, cancelScope);
                return StreamExecutionOutcome.httpError(statusCode, errBody,
                        Math.max(1L, System.currentTimeMillis() - startWallMs));
            }
            return read200Body(rawStream, activeStreamRef, contentType, attemptStartNanos, startWallMs,
                    totalDeadlineNanos, effectiveFirstTokenMs, effectiveIdleMs, clock, cancelScope, onContentDelta);
        } finally {
            closeQuietly(activeStreamRef.getAndSet(null));
            if (cancelScope != null) {
                cancelScope.clearAbort(abortAction);
            }
        }
    }

    /**
     * 读取 HTTP 200 响应流：若网关忽略 `stream=true` 直接返回普通完整 JSON，原地读取解析，绝不重复发起第二次请求。
     */
    static StreamExecutionOutcome read200Body(
            InputStream rawStream,
            AtomicReference<InputStream> activeStreamRef,
            String contentTypeLower,
            long attemptStartNanos,
            long startWallMs,
            long totalDeadlineNanos,
            long firstTokenTimeoutMs,
            long idleTimeoutMs,
            LongSupplier clock,
            RequestCancelScope cancelScope
    ) {
        return read200Body(rawStream, activeStreamRef, contentTypeLower, attemptStartNanos, startWallMs,
                totalDeadlineNanos, firstTokenTimeoutMs, idleTimeoutMs, clock, cancelScope, null);
    }

    static StreamExecutionOutcome read200Body(
            InputStream rawStream,
            AtomicReference<InputStream> activeStreamRef,
            String contentTypeLower,
            long attemptStartNanos,
            long startWallMs,
            long totalDeadlineNanos,
            long firstTokenTimeoutMs,
            long idleTimeoutMs,
            LongSupplier clock,
            RequestCancelScope cancelScope,
            Consumer<String> onContentDelta
    ) {
        long firstTokenTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(50L, firstTokenTimeoutMs));
        long idleTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(50L, idleTimeoutMs));

        AtomicBoolean inPlaceJsonMode = new AtomicBoolean(false);
        AtomicBoolean receivedMeaningfulDelta = new AtomicBoolean(false);
        AtomicLong lastMeaningfulNanos = new AtomicLong(attemptStartNanos);
        AtomicReference<TimeoutKind> timedOutKind = new AtomicReference<>(null);

        long minWindowMs = Math.min(Math.max(50L, firstTokenTimeoutMs), Math.max(50L, idleTimeoutMs));
        long pollIntervalMs = Math.min(200L, Math.max(15L, minWindowMs / 4L));

        ScheduledFuture<?> watchdog = STREAM_WATCHDOG.scheduleWithFixedDelay(() -> {
            long now = clock.getAsLong();
            if (now >= totalDeadlineNanos) {
                if (timedOutKind.compareAndSet(null, TimeoutKind.TOTAL)) {
                    closeQuietly(activeStreamRef.getAndSet(null));
                }
                return;
            }
            // 普通 JSON 原地读取退出流式首字/空闲超时，仅受统一总预算与主动取消约束
            if (inPlaceJsonMode.get()) {
                return;
            }
            if (!receivedMeaningfulDelta.get()) {
                if (now - attemptStartNanos >= firstTokenTimeoutNanos) {
                    if (timedOutKind.compareAndSet(null, TimeoutKind.FIRST_TOKEN)) {
                        closeQuietly(activeStreamRef.getAndSet(null));
                    }
                }
            } else {
                if (now - lastMeaningfulNanos.get() >= idleTimeoutNanos) {
                    if (timedOutKind.compareAndSet(null, TimeoutKind.IDLE)) {
                        closeQuietly(activeStreamRef.getAndSet(null));
                    }
                }
            }
        }, pollIntervalMs, pollIntervalMs, TimeUnit.MILLISECONDS);

        StringBuilder contentBuilder = new StringBuilder();
        Map<Integer, String[]> toolCallMeta = new TreeMap<>();
        Map<Integer, StringBuilder> toolCallArgs = new TreeMap<>();
        String requestId = "";
        String modelUsed = "";
        long created = 0L;
        int promptTokens = -1;
        int completionTokens = -1;
        int totalTokens = -1;
        int cachedTokens = 0;
        boolean usageKnown = false;
        long firstTokenMs = -1L;
        long firstContentMs = -1L;
        int reasoningChars = 0;
        String finishReason = "";
        boolean doneReceived = false;

        try {
            if (contentTypeLower != null && contentTypeLower.contains("application/json")) {
                inPlaceJsonMode.set(true);
                String jsonBody = readAllUtf8(rawStream, MAX_INPLACE_JSON_BYTES);
                if (cancelScope != null && cancelScope.isCancelled()) {
                    return StreamExecutionOutcome.failure(OutcomeKind.CANCELLED, 200, -1L, -1L, 0,
                            Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null, "用户已取消", null);
                }
                if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
                    return StreamExecutionOutcome.failure(OutcomeKind.INTERRUPTED, 200, -1L, -1L, 0,
                            Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null, "AI 请求已中断", null);
                }
                if (timedOutKind.get() != null) {
                    return buildTimeoutOutcome(timedOutKind.get(), -1, -1, -1, 0, false,
                            firstTokenMs, firstContentMs, reasoningChars,
                            startWallMs, finishReason, false, firstTokenTimeoutMs, idleTimeoutMs);
                }
                return StreamExecutionOutcome.inPlaceJson(200, jsonBody,
                        Math.max(1L, System.currentTimeMillis() - startWallMs));
            }

            // 嗅探首个非空白字节（跳过可能存在的 UTF-8 BOM）：若以 `{` 开头说明网关返回普通 JSON 而非 SSE
            PushbackInputStream pb = new PushbackInputStream(rawStream, 8);
            int firstByte = peekFirstNonWhitespaceByte(pb);
            if (firstByte == -1) {
                if (cancelScope != null && cancelScope.isCancelled()) {
                    return StreamExecutionOutcome.failure(OutcomeKind.CANCELLED, 200, -1L, -1L, 0,
                            Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null, "用户已取消", null);
                }
                if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
                    return StreamExecutionOutcome.failure(OutcomeKind.INTERRUPTED, 200, -1L, -1L, 0,
                            Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null, "AI 请求已中断", null);
                }
                if (timedOutKind.get() != null) {
                    return buildTimeoutOutcome(timedOutKind.get(), -1, -1, -1, 0, false,
                            firstTokenMs, firstContentMs, reasoningChars,
                            startWallMs, finishReason, false, firstTokenTimeoutMs, idleTimeoutMs);
                }
                return StreamExecutionOutcome.failure(OutcomeKind.STREAM_INTERRUPTED, 200, -1L, -1L, 0,
                        Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null,
                        "AI 流式响应为空或提前结束", null);
            }
            pb.unread(firstByte);
            if (firstByte == '{') {
                inPlaceJsonMode.set(true);
                String jsonBody = readAllUtf8(pb, MAX_INPLACE_JSON_BYTES);
                if (cancelScope != null && cancelScope.isCancelled()) {
                    return StreamExecutionOutcome.failure(OutcomeKind.CANCELLED, 200, -1L, -1L, 0,
                            Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null, "用户已取消", null);
                }
                if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
                    return StreamExecutionOutcome.failure(OutcomeKind.INTERRUPTED, 200, -1L, -1L, 0,
                            Math.max(1L, System.currentTimeMillis() - startWallMs), "", false, null, "AI 请求已中断", null);
                }
                if (timedOutKind.get() != null) {
                    return buildTimeoutOutcome(timedOutKind.get(), -1, -1, -1, 0, false,
                            firstTokenMs, firstContentMs, reasoningChars,
                            startWallMs, finishReason, false, firstTokenTimeoutMs, idleTimeoutMs);
                }
                return StreamExecutionOutcome.inPlaceJson(200, jsonBody,
                        Math.max(1L, System.currentTimeMillis() - startWallMs));
            }

            BufferedReader reader = new BufferedReader(new InputStreamReader(pb, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (cancelScope != null && cancelScope.isCancelled()) {
                    return StreamExecutionOutcome.failureWithUsage(OutcomeKind.CANCELLED, 200,
                            promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                            firstTokenMs, firstContentMs, reasoningChars,
                            Math.max(1L, System.currentTimeMillis() - startWallMs),
                            finishReason, receivedMeaningfulDelta.get(), null, -1, "", "用户已取消", null);
                }
                if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
                    return StreamExecutionOutcome.failureWithUsage(OutcomeKind.INTERRUPTED, 200,
                            promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                            firstTokenMs, firstContentMs, reasoningChars,
                            Math.max(1L, System.currentTimeMillis() - startWallMs),
                            finishReason, receivedMeaningfulDelta.get(), null, -1, "", "AI 请求已中断", null);
                }
                if (timedOutKind.get() != null) {
                    return buildTimeoutOutcome(timedOutKind.get(),
                            promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                            firstTokenMs, firstContentMs, reasoningChars,
                            startWallMs, finishReason, receivedMeaningfulDelta.get(), firstTokenTimeoutMs, idleTimeoutMs);
                }

                // 空行与 SSE 注释心跳（如 `: keep-alive`）绝不重置有效生成计时器
                if (line.isEmpty() || line.charAt(0) == ':') {
                    continue;
                }
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5);
                if (!data.isEmpty() && data.charAt(0) == ' ') {
                    data = data.substring(1);
                }
                data = data.trim();
                if (data.isEmpty()) {
                    continue;
                }
                if ("[DONE]".equals(data)) {
                    doneReceived = true;
                    break;
                }

                JSONObject chunk;
                try {
                    chunk = new JSONObject(data);
                } catch (Exception parseEx) {
                    // 损坏的 SSE 数据块不得静默跳过拼接，否则会导致正文缺字被误判为完整报告
                    return StreamExecutionOutcome.failureWithUsage(OutcomeKind.STREAM_INTERRUPTED, 200,
                            promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                            firstTokenMs, firstContentMs, reasoningChars,
                            Math.max(1L, System.currentTimeMillis() - startWallMs),
                            finishReason, receivedMeaningfulDelta.get(), null, -1, "",
                            "AI 流式数据块损坏，传输不完整", parseEx);
                }

                // 先解析 usage（包括同一数据块同时携带 usage 与 error，或末尾空 choices usage 块），避免丢失真实用量
                JSONObject usageObj = chunk.optJSONObject("usage");
                if (usageObj != null && !usageObj.isEmpty()) {
                    int p = usageObj.optInt("prompt_tokens", usageObj.optInt("input_tokens", -1));
                    int comp = usageObj.optInt("completion_tokens", usageObj.optInt("output_tokens", -1));
                    int tot = usageObj.optInt("total_tokens", -1);
                    if (tot < 0 && p >= 0 && comp >= 0) {
                        tot = p + comp;
                    }
                    int cached = AiService.extractCachedTokens(usageObj);
                    if (tot >= 0 || p >= 0 || comp >= 0) {
                        promptTokens = p;
                        completionTokens = comp;
                        totalTokens = tot;
                        cachedTokens = cached;
                        usageKnown = true;
                    }
                }

                // 部分中转站在 HTTP 200 SSE 中推送 error 事件：保留结构化状态、错误码与已解析的真实用量
                if (chunk.has("error") && !chunk.isNull("error")) {
                    SseErrorInfo errInfo = extractSseErrorInfo(chunk.opt("error"));
                    return StreamExecutionOutcome.failureWithUsage(OutcomeKind.STREAM_ERROR_EVENT, 200,
                            promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                            firstTokenMs, firstContentMs, reasoningChars,
                            Math.max(1L, System.currentTimeMillis() - startWallMs),
                            finishReason, receivedMeaningfulDelta.get(), null,
                            errInfo.status(), errInfo.code(), errInfo.message(), null);
                }

                if (requestId.isEmpty()) {
                    String id = chunk.optString("id", "");
                    if (!id.isBlank()) requestId = id.trim();
                }
                String chunkModel = chunk.optString("model", "");
                if (!chunkModel.isBlank()) {
                    modelUsed = chunkModel.trim();
                }
                if (created == 0L) {
                    long c = chunk.optLong("created", 0L);
                    if (c > 0L) created = c;
                }

                JSONArray choices = chunk.optJSONArray("choices");
                if (choices == null || choices.isEmpty()) {
                    continue;
                }
                JSONObject firstChoice = choices.optJSONObject(0);
                if (firstChoice == null) {
                    continue;
                }
                if (!firstChoice.isNull("finish_reason")) {
                    String fr = firstChoice.optString("finish_reason", "").trim();
                    if (!fr.isEmpty() && !"null".equalsIgnoreCase(fr)) {
                        finishReason = fr;
                    }
                }

                JSONObject delta = firstChoice.optJSONObject("delta");
                if (delta == null) {
                    delta = firstChoice.optJSONObject("message");
                }
                if (delta == null) {
                    continue;
                }

                String reasoningPart = extractReasoningDelta(delta);
                String contentPart = extractContentDelta(delta);
                JSONArray toolCallsDelta = delta.optJSONArray("tool_calls");

                long nowNanos = clock.getAsLong();
                long elapsedFromStartMs = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(nowNanos - attemptStartNanos));
                boolean meaningful = false;
                if (!reasoningPart.isEmpty()) {
                    reasoningChars += reasoningPart.length();
                    meaningful = true;
                }
                if (!contentPart.isEmpty()) {
                    contentBuilder.append(contentPart);
                    if (firstContentMs < 0L) {
                        firstContentMs = elapsedFromStartMs;
                    }
                    if (onContentDelta != null && toolCallMeta.isEmpty()) {
                        try { onContentDelta.accept(contentPart); } catch (Exception ignore) {}
                    }
                    meaningful = true;
                }
                if (toolCallsDelta != null && !toolCallsDelta.isEmpty()) {
                    for (int ti = 0; ti < toolCallsDelta.length(); ti++) {
                        JSONObject tc = toolCallsDelta.optJSONObject(ti);
                        if (tc == null) continue;
                        int idx = tc.optInt("index", ti);
                        String[] meta = toolCallMeta.computeIfAbsent(idx, k -> new String[]{"", ""});
                        StringBuilder args = toolCallArgs.computeIfAbsent(idx, k -> new StringBuilder());
                        String tcId = tc.optString("id", "");
                        if (!tcId.isBlank()) meta[0] = tcId.trim();
                        JSONObject fn = tc.optJSONObject("function");
                        if (fn != null) {
                            String fnName = fn.optString("name", "");
                            if (!fnName.isBlank()) meta[1] = meta[1].isEmpty() ? fnName.trim() : meta[1] + fnName;
                            String fnArgs = fn.optString("arguments", "");
                            if (!fnArgs.isEmpty()) args.append(fnArgs);
                        }
                        meaningful = true;
                    }
                }
                if (meaningful) {
                    if (firstTokenMs < 0L) {
                        firstTokenMs = elapsedFromStartMs;
                    }
                    receivedMeaningfulDelta.set(true);
                    lastMeaningfulNanos.set(nowNanos);
                }
            }

            long totalElapsedMs = Math.max(1L, System.currentTimeMillis() - startWallMs);
            if (cancelScope != null && cancelScope.isCancelled()) {
                return StreamExecutionOutcome.failureWithUsage(OutcomeKind.CANCELLED, 200,
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                        finishReason, receivedMeaningfulDelta.get(), null, -1, "", "用户已取消", null);
            }
            if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
                return StreamExecutionOutcome.failureWithUsage(OutcomeKind.INTERRUPTED, 200,
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                        finishReason, receivedMeaningfulDelta.get(), null, -1, "", "AI 请求已中断", null);
            }
            if (timedOutKind.get() != null) {
                return buildTimeoutOutcome(timedOutKind.get(),
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars,
                        startWallMs, finishReason, receivedMeaningfulDelta.get(), firstTokenTimeoutMs, idleTimeoutMs);
            }

            // 明确识别模型主动截断与内容审核拦截：严禁当作正常完成送入付费 JSON 修复或兜底
            String lowerFinish = finishReason.toLowerCase(Locale.ROOT);
            if ("length".equals(lowerFinish) || "max_tokens".equals(lowerFinish)) {
                return StreamExecutionOutcome.failureWithUsage(OutcomeKind.OUTPUT_TRUNCATED, 200,
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                        finishReason, true, null, -1, "", "AI 输出达到模型长度上限被截断", null);
            }
            if ("content_filter".equals(lowerFinish)) {
                return StreamExecutionOutcome.failureWithUsage(OutcomeKind.CONTENT_FILTERED, 200,
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                        finishReason, true, null, -1, "", "服务商内容审核拦截，未能完整返回内容", null);
            }

            // 正常 EOF 完整性校验：仅正常结束原因（stop/tool_calls/function_call/end_turn/completed）或收到 [DONE] 且无异常结束原因视为完整
            boolean completedNormally = "stop".equals(lowerFinish)
                    || "tool_calls".equals(lowerFinish)
                    || "function_call".equals(lowerFinish)
                    || "end_turn".equals(lowerFinish)
                    || "completed".equals(lowerFinish)
                    || (doneReceived && lowerFinish.isEmpty());
            if (!completedNormally) {
                return StreamExecutionOutcome.failureWithUsage(OutcomeKind.STREAM_INTERRUPTED, 200,
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                        finishReason, receivedMeaningfulDelta.get(), null, -1, "",
                        "AI 流式响应在正常结束前断开", null);
            }

            List<RawToolCall> collectedTools = new ArrayList<>();
            for (var entry : toolCallMeta.entrySet()) {
                String[] meta = entry.getValue();
                if (meta[1] != null && !meta[1].isBlank()) {
                    String tcId = meta[0] != null && !meta[0].isBlank() ? meta[0] : ("call_" + entry.getKey());
                    String args = toolCallArgs.containsKey(entry.getKey()) ? toolCallArgs.get(entry.getKey()).toString() : "{}";
                    collectedTools.add(new RawToolCall(tcId, meta[1].trim(), args.isBlank() ? "{}" : args));
                }
            }

            String cleanedContent = AiService.stripThinkingBlocks(contentBuilder.toString());
            if (cleanedContent.isBlank() && collectedTools.isEmpty()) {
                return StreamExecutionOutcome.failureWithUsage(OutcomeKind.EMPTY_RESPONSE, 200,
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                        finishReason, receivedMeaningfulDelta.get(), null, -1, "",
                        "AI 流式返回正文为空", null);
            }

            return new StreamExecutionOutcome(
                    OutcomeKind.STREAM_SUCCESS, 200, "", cleanedContent, modelUsed, requestId, created,
                    promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                    firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs, finishReason,
                    receivedMeaningfulDelta.get(), null, -1, "", "", null, List.copyOf(collectedTools)
            );
        } catch (IOException ioe) {
            long totalElapsedMs = Math.max(1L, System.currentTimeMillis() - startWallMs);
            if (cancelScope != null && cancelScope.isCancelled()) {
                return StreamExecutionOutcome.failureWithUsage(OutcomeKind.CANCELLED, 200,
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                        finishReason, receivedMeaningfulDelta.get(), null, -1, "", "用户已取消", ioe);
            }
            if ((cancelScope != null && cancelScope.isShutdownAborted()) || Thread.currentThread().isInterrupted()) {
                return StreamExecutionOutcome.failureWithUsage(OutcomeKind.INTERRUPTED, 200,
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                        finishReason, receivedMeaningfulDelta.get(), null, -1, "", "AI 请求已中断", ioe);
            }
            if (timedOutKind.get() != null) {
                return buildTimeoutOutcome(timedOutKind.get(),
                        promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                        firstTokenMs, firstContentMs, reasoningChars,
                        startWallMs, finishReason, receivedMeaningfulDelta.get(), firstTokenTimeoutMs, idleTimeoutMs);
            }
            OutcomeKind kind = receivedMeaningfulDelta.get()
                    ? OutcomeKind.STREAM_INTERRUPTED
                    : OutcomeKind.NETWORK_ERROR;
            return StreamExecutionOutcome.failureWithUsage(kind, 200,
                    promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                    firstTokenMs, firstContentMs, reasoningChars, totalElapsedMs,
                    finishReason, receivedMeaningfulDelta.get(), null, -1, "", ioe.getMessage(), ioe);
        } finally {
            watchdog.cancel(false);
        }
    }

    private static StreamExecutionOutcome buildTimeoutOutcome(
            TimeoutKind kind,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            int cachedTokens,
            boolean usageKnown,
            long firstTokenMs,
            long firstContentMs,
            int reasoningChars,
            long startWallMs,
            String finishReason,
            boolean receivedMeaningfulDelta,
            long firstTokenTimeoutMs,
            long idleTimeoutMs
    ) {
        long elapsed = Math.max(1L, System.currentTimeMillis() - startWallMs);
        String msg = switch (kind) {
            case FIRST_TOKEN -> "等待 AI 首个有效响应超时(" + firstTokenTimeoutMs + "ms)";
            case IDLE -> "AI 流式生成中途空闲超时(" + idleTimeoutMs + "ms 无新内容)";
            case TOTAL -> "AI 流式生成超过单次总时长上限";
        };
        return StreamExecutionOutcome.failureWithUsage(OutcomeKind.TIMEOUT, 200,
                promptTokens, completionTokens, totalTokens, cachedTokens, usageKnown,
                firstTokenMs, firstContentMs, reasoningChars, elapsed, finishReason,
                receivedMeaningfulDelta, kind, -1, "", msg, null);
    }

    private static String extractReasoningDelta(JSONObject delta) {
        for (String key : new String[]{"reasoning_content", "reasoning"}) {
            if (delta.has(key) && !delta.isNull(key)) {
                Object val = delta.opt(key);
                if (val instanceof String s && !s.isEmpty()) {
                    return s;
                }
            }
        }
        return "";
    }

    private static String extractContentDelta(JSONObject delta) {
        if (!delta.has("content") || delta.isNull("content")) {
            return "";
        }
        Object contentObj = delta.opt("content");
        if (contentObj instanceof String s) {
            return s;
        }
        if (contentObj instanceof JSONArray arr) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject part = arr.optJSONObject(i);
                if (part != null && !part.isNull("text")) {
                    String text = part.optString("text", "");
                    if (!text.isEmpty()) sb.append(text);
                }
            }
            return sb.toString();
        }
        return "";
    }

    private record SseErrorInfo(int status, String code, String message) {}

    private static SseErrorInfo extractSseErrorInfo(Object errorObj) {
        if (errorObj instanceof JSONObject obj) {
            int status = obj.optInt("status", obj.optInt("status_code", obj.optInt("http_status", -1)));
            String code = "";
            if (!obj.isNull("code")) {
                Object rawCode = obj.opt("code");
                if (rawCode instanceof Number num) {
                    int n = num.intValue();
                    if (status <= 0 && n >= 400 && n <= 599) status = n;
                    code = String.valueOf(n);
                } else if (rawCode instanceof String s && !s.isBlank()) {
                    code = s.trim();
                    if (status <= 0 && code.matches("[45]\\d\\d")) {
                        status = Integer.parseInt(code);
                    }
                }
            }
            if (code.isEmpty() && !obj.isNull("type")) {
                String t = obj.optString("type", "").trim();
                if (!t.isEmpty()) code = t;
            }
            String msg = obj.optString("message", obj.optString("msg", "")).trim();
            if (msg.isEmpty()) msg = obj.toString();
            return new SseErrorInfo(status, code, msg);
        }
        return new SseErrorInfo(-1, "", String.valueOf(errorObj));
    }

    private static int peekFirstNonWhitespaceByte(PushbackInputStream pb) throws IOException {
        int b = pb.read();
        // 跳过 UTF-8 BOM (EF BB BF)
        if (b == 0xEF) {
            int b2 = pb.read();
            int b3 = pb.read();
            if (b2 == 0xBB && b3 == 0xBF) {
                b = pb.read();
            } else {
                if (b3 != -1) pb.unread(b3);
                if (b2 != -1) pb.unread(b2);
            }
        }
        while (b == ' ' || b == '\t' || b == '\r' || b == '\n') {
            b = pb.read();
        }
        return b;
    }

    private static String readBoundedString(
            InputStream stream,
            AtomicReference<InputStream> activeStreamRef,
            int maxBytes,
            long totalDeadlineNanos,
            LongSupplier clock,
            RequestCancelScope cancelScope
    ) {
        if (stream == null) return "";
        long remainingMs = Math.max(50L, TimeUnit.NANOSECONDS.toMillis(totalDeadlineNanos - clock.getAsLong()));
        ScheduledFuture<?> guard = STREAM_WATCHDOG.schedule(
                () -> closeQuietly(activeStreamRef.getAndSet(null)),
                remainingMs, TimeUnit.MILLISECONDS
        );
        try {
            return readAllUtf8(stream, maxBytes);
        } catch (IOException ignored) {
            return "";
        } finally {
            guard.cancel(false);
        }
    }

    private static String readAllUtf8(InputStream in, int maxBytes) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            int toWrite = Math.min(n, maxBytes - total);
            if (toWrite > 0) {
                out.write(buf, 0, toWrite);
                total += toWrite;
            }
            if (total >= maxBytes) {
                break;
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (Exception ignore) {
            }
        }
    }
}
