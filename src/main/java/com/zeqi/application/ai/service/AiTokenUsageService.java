package com.zeqi.application.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.zeqi.application.ai.AiRoutingModels.*;
import com.zeqi.application.ai.entity.AiTokenUsageLogEntity;
import com.zeqi.application.ai.mapper.AiTokenUsageLogMapper;
import com.zeqi.application.scoring.service.ScoringWriteLock;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * T-31 纯本地 Token 用量账本与日预算服务（供现网 AiService 与 v1.3.0 LangChain4j 共同复用）。
 * <p>
 * 关键工程契约：
 * <ol>
 *     <li>每次远端请求结束时先<strong>同步累加</strong>内存当日计数器（按场景分桶），避免异步落盘延迟或队列满导致 v1.3.0 日预算低估；</li>
 *     <li>持久化经 256 有界单写守护执行器 + {@link ScoringWriteLock} 串行短事务写入，绝不与业务写事务撞 SQLITE_BUSY；</li>
 *     <li>严格按币种（CNY / USD）分开汇总估算费用，绝不跨币种相加；自动保留最近 180 天明细。</li>
 * </ol>
 */
@Slf4j
@Service
@DependsOn("scoringSchemaInitializer")
public class AiTokenUsageService {

    static final int RETENTION_DAYS = 180;
    static final int QUEUE_CAPACITY = 256;
    private static final DateTimeFormatter ISO_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final AiTokenUsageLogMapper usageMapper;
    private volatile Clock clock = Clock.systemDefaultZone();

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    private final AtomicReference<String> counterDayKey = new AtomicReference<>("");
    private final ConcurrentHashMap<String, AtomicLong> todayTokensByScene = new ConcurrentHashMap<>();
    private final AtomicLong todayAgentAuxTokens = new AtomicLong(0L);
    private final AtomicLong reservedAgentTokens = new AtomicLong(0L);
    private final AtomicLong droppedCount = new AtomicLong(0L);
    private final AtomicLong clearGeneration = new AtomicLong(0L);
    private final AtomicReference<String> lastPrunedDay = new AtomicReference<>("");
    private final ThreadPoolExecutor writerExecutor;

    @Autowired
    public AiTokenUsageService(AiTokenUsageLogMapper usageMapper) {
        this(usageMapper, Clock.systemDefaultZone());
    }

    public AiTokenUsageService(AiTokenUsageLogMapper usageMapper, Clock clock) {
        this.usageMapper = usageMapper;
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        this.writerExecutor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, "zeqi-ai-usage-writer");
                    t.setDaemon(true);
                    return t;
                },
                (rejected, executor) -> {
                    if (executor.isShutdown()) {
                        droppedCount.incrementAndGet();
                        return;
                    }
                    Runnable evicted = executor.getQueue().poll();
                    if (evicted != null) {
                        long drops = droppedCount.incrementAndGet();
                        if (drops == 1 || drops % 20 == 0) {
                            log.warn("AI 用量账本写入队列已满（capacity={}），已丢弃最旧记录累计 {} 条", QUEUE_CAPACITY, drops);
                        }
                    }
                    if (!executor.getQueue().offer(rejected)) {
                        droppedCount.incrementAndGet();
                    }
                }
        );
    }

    public void setTransactionManagerForTesting(PlatformTransactionManager transactionManager) {
        this.transactionManager = transactionManager;
    }

    public void setClockForTesting(Clock clock) {
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        refreshTodayCountersFromDb();
    }

    @PostConstruct
    public void initialize() {
        refreshTodayCountersFromDb();
    }

    @PreDestroy
    public void shutdown() {
        writerExecutor.shutdown();
        try {
            if (!writerExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                writerExecutor.shutdownNow();
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            writerExecutor.shutdownNow();
        }
    }

    /** 便于单测等待异步写入排空后立即断言 SQLite 行。 */
    public void flushForTesting() {
        try {
            writerExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
        } catch (Exception ignore) {
        }
    }

    public long getDroppedCount() {
        return droppedCount.get();
    }

    public void record(UsageRecordEvent event) {
        if (event == null || event.scene() == null) return;
        String dayKey = todayKey();
        ensureCounterDay(dayKey);

        int prompt = Math.max(0, event.promptTokens());
        int completion = Math.max(0, event.completionTokens());
        int cached = Math.max(0, event.cachedTokens());
        int total = event.totalTokens() >= 0 ? event.totalTokens() : (prompt + completion);
        boolean usageKnown = event.usageKnown() && (event.totalTokens() >= 0 || event.promptTokens() >= 0 || event.completionTokens() >= 0);
        if (!usageKnown) {
            prompt = 0;
            completion = 0;
            cached = 0;
            total = 0;
        }

        // 先同步累加当日内存计数，确保日预算门禁绝不低估
        if (total > 0) {
            todayTokensByScene.computeIfAbsent(event.scene().name(), k -> new AtomicLong(0L)).addAndGet(total);
        }

        String currency = normalizeCurrency(event.currency());
        Double estimatedCost = computeEstimatedCost(
                prompt, completion, usageKnown, event.inputPricePer1m(), event.outputPricePer1m(), event.freeOrLocal());

        AiTokenUsageLogEntity entity = new AiTokenUsageLogEntity();
        entity.setDayKey(dayKey);
        entity.setSceneKey(event.scene().name());
        entity.setProviderId(nonBlankOr(event.providerId(), "primary"));
        entity.setProviderName(event.providerName() != null ? event.providerName() : "");
        entity.setModelName(event.modelName() != null ? event.modelName() : "");
        entity.setPromptTokens(prompt);
        entity.setCompletionTokens(completion);
        entity.setCachedTokens(cached);
        entity.setTotalTokens(total);
        entity.setUsageKnown(usageKnown ? 1 : 0);
        entity.setEstimatedCost(estimatedCost);
        entity.setCurrency(currency);
        entity.setElapsedMs(Math.max(0L, event.elapsedMs()));
        entity.setSuccess(event.success() ? 1 : 0);
        entity.setFallbackUsed(event.fallbackUsed() ? 1 : 0);
        entity.setErrorCode(sanitizeErrorCode(event.errorCode()));
        entity.setSessionId(event.sessionId());
        entity.setCreatedAt(LocalDateTime.now(clock).format(ISO_FMT));

        long generation = clearGeneration.get();
        try {
            writerExecutor.execute(() -> persistEntry(entity, dayKey, generation));
        } catch (RejectedExecutionException ignore) {
            droppedCount.incrementAndGet();
        }
    }

    public record BudgetReservation(long reserved, long dailyLimit, long currentUsed, boolean allowed) {}

    /**
     * M4-0 纯内存 AtomicLong CAS 日预算闸门：并发请求前原子预留估算额度，绝不穿顶；
     * dailyLimit <= 0 表示关闭预算限制，直接放行。
     */
    public BudgetReservation tryReserveDailyBudget(Set<AiScene> scenes, long dailyLimit, long estimatedTokens) {
        String today = todayKey();
        ensureCounterDay(today);
        Set<String> keys = toSceneKeys(scenes);
        boolean includeAux = includesAgentAux(scenes);
        long dbTotal = queryDbTokensForDay(today, keys);
        long initialUsed = Math.max(readMemTokens(keys), dbTotal) + (includeAux ? todayAgentAuxTokens.get() : 0L);
        if (dailyLimit <= 0L) {
            return new BudgetReservation(0L, 0L, initialUsed, true);
        }
        long est = Math.max(1L, estimatedTokens);
        while (true) {
            long used = Math.max(readMemTokens(keys), dbTotal) + (includeAux ? todayAgentAuxTokens.get() : 0L);
            long currentReserved = reservedAgentTokens.get();
            if (used + currentReserved + est > dailyLimit) {
                return new BudgetReservation(0L, dailyLimit, used + currentReserved, false);
            }
            if (reservedAgentTokens.compareAndSet(currentReserved, currentReserved + est)) {
                return new BudgetReservation(est, dailyLimit, used + currentReserved + est, true);
            }
        }
    }

    /** 记录由参谋间接触发的子任务（如简历定制）消耗的 Token，使其纳入参谋日预算而不污染 T-31 场景账本。 */
    public void addAgentAuxTokens(long delta) {
        if (delta <= 0L) return;
        ensureCounterDay(todayKey());
        todayAgentAuxTokens.addAndGet(delta);
    }

    /** 返回当前在途预留的参谋 Token 总额，供同轮多步循环准确计算剩余预算。 */
    public long getReservedAgentTokens() {
        return reservedAgentTokens.get();
    }

    /** 请求完成（实际用量已通过 record 记账）或异常退出时归还预留额度。 */
    public void releaseDailyBudgetReservation(long reserved) {
        if (reserved <= 0L) return;
        while (true) {
            long cur = reservedAgentTokens.get();
            long next = Math.max(0L, cur - reserved);
            if (reservedAgentTokens.compareAndSet(cur, next)) return;
        }
    }

    public long getReservedAgentTokensForTesting() {
        return reservedAgentTokens.get();
    }

    /**
     * 供 v1.3.0 智能体每日 Token 预算上限直接复用：融合内存当日累加与 SQLite 汇总，取较大值杜绝低估。
     */
    public long getTodayTokens(Set<AiScene> scenes) {
        String today = todayKey();
        ensureCounterDay(today);
        Set<String> keys = toSceneKeys(scenes);
        long memTotal = readMemTokens(keys);
        long dbTotal = queryDbTokensForDay(today, keys);
        long aux = includesAgentAux(scenes) ? todayAgentAuxTokens.get() : 0L;
        return Math.max(memTotal, dbTotal) + aux;
    }

    private static Set<String> toSceneKeys(Set<AiScene> scenes) {
        Set<String> keys = new HashSet<>();
        if (scenes != null && !scenes.isEmpty()) {
            for (AiScene s : scenes) {
                if (s != null) keys.add(s.name());
            }
        }
        return keys;
    }

    private static boolean includesAgentAux(Set<AiScene> scenes) {
        return scenes != null && scenes.contains(AiScene.AGENT_CHAT);
    }

    private long readMemTokens(Set<String> keys) {
        long memTotal = 0L;
        for (Map.Entry<String, AtomicLong> entry : todayTokensByScene.entrySet()) {
            if (keys.isEmpty() || keys.contains(entry.getKey())) {
                memTotal += entry.getValue().get();
            }
        }
        return memTotal;
    }

    public UsageSummaryDto summarize(int requestedDays) {
        int days = Math.max(1, Math.min(RETENTION_DAYS, requestedDays > 0 ? requestedDays : 30));
        LocalDate todayDate = LocalDate.now(clock);
        String todayStr = todayDate.toString();
        String start7 = todayDate.minusDays(6).toString();
        String start30 = todayDate.minusDays(29).toString();
        String startWindow = todayDate.minusDays(days - 1L).toString();
        String earliest = startWindow.compareTo(start30) < 0 ? startWindow : start30;

        List<AiTokenUsageLogEntity> rows = usageMapper != null
                ? usageMapper.selectList(new LambdaQueryWrapper<AiTokenUsageLogEntity>()
                        .ge(AiTokenUsageLogEntity::getDayKey, earliest)
                        .orderByDesc(AiTokenUsageLogEntity::getId))
                : List.of();
        if (rows == null) rows = List.of();

        WindowAcc accToday = new WindowAcc();
        WindowAcc acc7 = new WindowAcc();
        WindowAcc acc30 = new WindowAcc();
        WindowAcc accWin = new WindowAcc();
        Map<String, SceneAcc> sceneMap = new LinkedHashMap<>();
        Map<String, ProviderAcc> providerMap = new LinkedHashMap<>();

        for (AiTokenUsageLogEntity r : rows) {
            String dk = r.getDayKey() != null ? r.getDayKey() : "";
            if (dk.equals(todayStr)) accToday.add(r);
            if (dk.compareTo(start7) >= 0) acc7.add(r);
            if (dk.compareTo(start30) >= 0) acc30.add(r);
            if (dk.compareTo(startWindow) >= 0) {
                accWin.add(r);
                String sk = nonBlankOr(r.getSceneKey(), "QUICK_ASSIST");
                sceneMap.computeIfAbsent(sk, SceneAcc::new).add(r);
                String pid = nonBlankOr(r.getProviderId(), "primary");
                String pname = nonBlankOr(r.getProviderName(), pid);
                providerMap.computeIfAbsent(pid, k -> new ProviderAcc(k, pname)).add(r);
            }
        }

        List<SceneUsageItemDto> byScene = sceneMap.values().stream()
                .map(SceneAcc::toDto)
                .sorted(Comparator.comparingLong(SceneUsageItemDto::getTotalTokens)
                        .thenComparingLong(SceneUsageItemDto::getCalls).reversed())
                .toList();

        List<ProviderUsageItemDto> byProvider = providerMap.values().stream()
                .map(ProviderAcc::toDto)
                .sorted(Comparator.comparingLong(ProviderUsageItemDto::getTotalTokens)
                        .thenComparingLong(ProviderUsageItemDto::getCalls).reversed())
                .toList();

        return UsageSummaryDto.builder()
                .days(days)
                .droppedCount(droppedCount.get())
                .today(accToday.toDto())
                .days7(acc7.toDto())
                .days30(acc30.toDto())
                .window(accWin.toDto())
                .byScene(byScene)
                .byProvider(byProvider)
                .build();
    }

    public void clearAll() {
        if (usageMapper == null) {
            clearGeneration.incrementAndGet();
            todayTokensByScene.clear();
            todayAgentAuxTokens.set(0L);
            reservedAgentTokens.set(0L);
            counterDayKey.set(todayKey());
            return;
        }
        ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::lockUsageWrites,
                () -> {
                    clearGeneration.incrementAndGet();
                    usageMapper.delete(null);
                    todayTokensByScene.clear();
                    todayAgentAuxTokens.set(0L);
                    reservedAgentTokens.set(0L);
                    counterDayKey.set(todayKey());
                    return null;
                }
        );
    }

    private void persistEntry(AiTokenUsageLogEntity entity, String dayKey, long generation) {
        try {
            ScoringWriteLock.executeInWriteTransaction(
                    transactionManager,
                    this::lockUsageWrites,
                    () -> {
                        if (generation != clearGeneration.get()) {
                            return null;
                        }
                        usageMapper.insert(entity);
                        if (!dayKey.equals(lastPrunedDay.get())) {
                            String cutoff = LocalDate.now(clock).minusDays(RETENTION_DAYS).toString();
                            usageMapper.delete(new LambdaQueryWrapper<AiTokenUsageLogEntity>()
                                    .lt(AiTokenUsageLogEntity::getDayKey, cutoff));
                            lastPrunedDay.set(dayKey);
                        }
                        return null;
                    }
            );
        } catch (Exception e) {
            log.debug("异步写入 AI Token 用量账本失败（不影响业务主链路）: {}", e.getMessage());
        }
    }

    private void lockUsageWrites() {
        usageMapper.update(null, new UpdateWrapper<AiTokenUsageLogEntity>().setSql("id = id").apply("1 = 0"));
    }

    private void refreshTodayCountersFromDb() {
        String today = todayKey();
        counterDayKey.set(today);
        todayTokensByScene.clear();
        if (usageMapper == null) return;
        try {
            List<AiTokenUsageLogEntity> rows = usageMapper.selectList(
                    new LambdaQueryWrapper<AiTokenUsageLogEntity>()
                            .eq(AiTokenUsageLogEntity::getDayKey, today)
            );
            if (rows != null) {
                for (AiTokenUsageLogEntity r : rows) {
                    int total = r.getTotalTokens() != null ? Math.max(0, r.getTotalTokens()) : 0;
                    if (total > 0 && r.getSceneKey() != null) {
                        todayTokensByScene.computeIfAbsent(r.getSceneKey(), k -> new AtomicLong(0L)).addAndGet(total);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("初始化当日 AI Token 计数器失败（忽略）: {}", e.getMessage());
        }
    }

    private long queryDbTokensForDay(String dayKey, Set<String> sceneKeys) {
        if (usageMapper == null) return 0L;
        try {
            LambdaQueryWrapper<AiTokenUsageLogEntity> qw = new LambdaQueryWrapper<AiTokenUsageLogEntity>()
                    .eq(AiTokenUsageLogEntity::getDayKey, dayKey);
            if (sceneKeys != null && !sceneKeys.isEmpty()) {
                qw.in(AiTokenUsageLogEntity::getSceneKey, sceneKeys);
            }
            List<AiTokenUsageLogEntity> rows = usageMapper.selectList(qw);
            long sum = 0L;
            if (rows != null) {
                for (AiTokenUsageLogEntity r : rows) {
                    if (r.getTotalTokens() != null && r.getTotalTokens() > 0) {
                        sum += r.getTotalTokens();
                    }
                }
            }
            return sum;
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private void ensureCounterDay(String today) {
        String prev = counterDayKey.get();
        if (!today.equals(prev) && counterDayKey.compareAndSet(prev, today)) {
            todayTokensByScene.clear();
            todayAgentAuxTokens.set(0L);
            reservedAgentTokens.set(0L);
        }
    }

    private String todayKey() {
        return LocalDate.now(clock).toString();
    }

    static Double computeEstimatedCost(
            int promptTokens,
            int completionTokens,
            boolean usageKnown,
            Double inputPricePer1m,
            Double outputPricePer1m,
            boolean freeOrLocal
    ) {
        if (freeOrLocal) return 0.0;
        if (!usageKnown) return null;
        if (inputPricePer1m == null && outputPricePer1m == null) return null;
        double inRate = inputPricePer1m != null && inputPricePer1m >= 0 ? inputPricePer1m : 0.0;
        double outRate = outputPricePer1m != null && outputPricePer1m >= 0 ? outputPricePer1m : 0.0;
        double raw = (promptTokens / 1_000_000.0) * inRate + (completionTokens / 1_000_000.0) * outRate;
        return Math.round(raw * 1_000_000.0) / 1_000_000.0;
    }

    private static String normalizeCurrency(String raw) {
        return "USD".equalsIgnoreCase(raw) ? "USD" : "CNY";
    }

    private static String sanitizeErrorCode(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_\\-]", "");
        return clean.length() > 40 ? clean.substring(0, 40) : clean;
    }

    private static String nonBlankOr(String v, String fallback) {
        return (v != null && !v.isBlank()) ? v.trim() : fallback;
    }

    private static double roundCost(double val) {
        return Math.round(val * 10_000.0) / 10_000.0;
    }

    private static final class WindowAcc {
        long calls;
        long successCalls;
        long fallbackCalls;
        long promptTokens;
        long completionTokens;
        long cachedTokens;
        long totalTokens;
        final Map<String, Double> costByCurrency = new LinkedHashMap<>();

        void add(AiTokenUsageLogEntity r) {
            calls++;
            if (Integer.valueOf(1).equals(r.getSuccess())) successCalls++;
            if (Integer.valueOf(1).equals(r.getFallbackUsed())) fallbackCalls++;
            promptTokens += Math.max(0, r.getPromptTokens() != null ? r.getPromptTokens() : 0);
            completionTokens += Math.max(0, r.getCompletionTokens() != null ? r.getCompletionTokens() : 0);
            cachedTokens += Math.max(0, r.getCachedTokens() != null ? r.getCachedTokens() : 0);
            totalTokens += Math.max(0, r.getTotalTokens() != null ? r.getTotalTokens() : 0);
            if (r.getEstimatedCost() != null) {
                String cur = normalizeCurrency(r.getCurrency());
                costByCurrency.merge(cur, r.getEstimatedCost(), Double::sum);
            }
        }

        UsageWindowDto toDto() {
            Map<String, Double> rounded = new LinkedHashMap<>();
            costByCurrency.forEach((k, v) -> rounded.put(k, roundCost(v)));
            double rate = calls > 0 ? Math.round((successCalls * 1000.0) / calls) / 1000.0 : 1.0;
            return UsageWindowDto.builder()
                    .calls(calls)
                    .successCalls(successCalls)
                    .successRate(rate)
                    .promptTokens(promptTokens)
                    .completionTokens(completionTokens)
                    .cachedTokens(cachedTokens)
                    .totalTokens(totalTokens)
                    .fallbackCalls(fallbackCalls)
                    .costByCurrency(rounded)
                    .build();
        }
    }

    private static final class SceneAcc {
        final String sceneKey;
        long calls;
        long successCalls;
        long totalTokens;
        long cachedTokens;
        final Map<String, Double> costByCurrency = new LinkedHashMap<>();

        SceneAcc(String sceneKey) {
            this.sceneKey = sceneKey;
        }

        void add(AiTokenUsageLogEntity r) {
            calls++;
            if (Integer.valueOf(1).equals(r.getSuccess())) successCalls++;
            totalTokens += Math.max(0, r.getTotalTokens() != null ? r.getTotalTokens() : 0);
            cachedTokens += Math.max(0, r.getCachedTokens() != null ? r.getCachedTokens() : 0);
            if (r.getEstimatedCost() != null) {
                costByCurrency.merge(normalizeCurrency(r.getCurrency()), r.getEstimatedCost(), Double::sum);
            }
        }

        SceneUsageItemDto toDto() {
            AiScene scene = AiScene.fromKey(sceneKey);
            Map<String, Double> rounded = new LinkedHashMap<>();
            costByCurrency.forEach((k, v) -> rounded.put(k, roundCost(v)));
            return SceneUsageItemDto.builder()
                    .sceneKey(sceneKey)
                    .displayName(scene != null ? scene.displayName() : sceneKey)
                    .calls(calls)
                    .successCalls(successCalls)
                    .totalTokens(totalTokens)
                    .cachedTokens(cachedTokens)
                    .costByCurrency(rounded)
                    .build();
        }
    }

    private static final class ProviderAcc {
        final String providerId;
        String providerName;
        long calls;
        long successCalls;
        long fallbackCalls;
        long totalTokens;
        long cachedTokens;
        final Map<String, Double> costByCurrency = new LinkedHashMap<>();

        ProviderAcc(String providerId, String providerName) {
            this.providerId = providerId;
            this.providerName = providerName;
        }

        void add(AiTokenUsageLogEntity r) {
            calls++;
            if (r.getProviderName() != null && !r.getProviderName().isBlank()) {
                this.providerName = r.getProviderName();
            }
            if (Integer.valueOf(1).equals(r.getSuccess())) successCalls++;
            if (Integer.valueOf(1).equals(r.getFallbackUsed())) fallbackCalls++;
            totalTokens += Math.max(0, r.getTotalTokens() != null ? r.getTotalTokens() : 0);
            cachedTokens += Math.max(0, r.getCachedTokens() != null ? r.getCachedTokens() : 0);
            if (r.getEstimatedCost() != null) {
                costByCurrency.merge(normalizeCurrency(r.getCurrency()), r.getEstimatedCost(), Double::sum);
            }
        }

        ProviderUsageItemDto toDto() {
            Map<String, Double> rounded = new LinkedHashMap<>();
            costByCurrency.forEach((k, v) -> rounded.put(k, roundCost(v)));
            return ProviderUsageItemDto.builder()
                    .providerId(providerId)
                    .providerName(providerName)
                    .calls(calls)
                    .successCalls(successCalls)
                    .fallbackCalls(fallbackCalls)
                    .totalTokens(totalTokens)
                    .cachedTokens(cachedTokens)
                    .costByCurrency(rounded)
                    .build();
        }
    }
}
