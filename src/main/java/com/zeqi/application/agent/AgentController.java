package com.zeqi.application.agent;

import com.zeqi.application.ai.AiRoutingModels;
import com.zeqi.application.ai.service.AiRouteResolverService;
import com.zeqi.application.scoring.service.ResumeDocumentExtractor;
import com.zeqi.application.security.AuthLockService;
import com.zeqi.application.security.LocalAccessGuard;
import com.zeqi.application.service.AiChatStreamClient;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.zeqi.application.agent.AgentModels.*;

@Slf4j
@RestController
@RequestMapping("/api/agent")
public class AgentController {
    private static final int MAX_EXTRACTED_ATTACHMENT_CHARS = 6000;

    private final AgentStore store;
    private final AgentWorkbenchService workbench;
    private final AgentRuntimeService runtime;
    private final AgentProposalService proposals;
    private final ResumeDocumentExtractor documentExtractor;
    private final AiRouteResolverService routeResolver;

    public AgentController(
            AgentStore store,
            AgentWorkbenchService workbench,
            AgentRuntimeService runtime,
            AgentProposalService proposals
    ) {
        this(store, workbench, runtime, proposals, new ResumeDocumentExtractor(), null);
    }

    @Autowired
    public AgentController(
            AgentStore store,
            AgentWorkbenchService workbench,
            AgentRuntimeService runtime,
            AgentProposalService proposals,
            ResumeDocumentExtractor documentExtractor,
            @Autowired(required = false) AiRouteResolverService routeResolver
    ) {
        this.store = store;
        this.workbench = workbench;
        this.runtime = runtime;
        this.proposals = proposals;
        this.documentExtractor = documentExtractor != null ? documentExtractor : new ResumeDocumentExtractor();
        this.routeResolver = routeResolver;
    }

    private final ConcurrentHashMap<String, AiChatStreamClient.RequestCancelScope> activeRuns = new ConcurrentHashMap<>();
    private final ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor();

    @PreDestroy
    void shutdownStreams() {
        activeRuns.values().forEach(AiChatStreamClient.RequestCancelScope::cancel);
        activeRuns.clear();
        streamExecutor.shutdownNow();
    }

    @ModelAttribute
    void protect(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        LocalAccessGuard.requireLocalAccess(request, "请在本机或已解锁会话中使用择栖参谋");
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())
                && !AuthLockService.CSRF_HEADER_VALUE.equals(request.getHeader(AuthLockService.CSRF_HEADER_NAME))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "请通过择栖页面操作");
        }
    }

    @GetMapping("/workbench")
    public WorkbenchBrief workbench() {
        return workbench.buildBrief();
    }

    @GetMapping("/sessions")
    public List<SessionSummary> listSessions() {
        return store.listSessions(30);
    }

    @GetMapping("/sessions/{id}")
    public SessionDetail getSession(@PathVariable String id) {
        SessionSummary summary = store.findSession(id);
        if (summary == null) throw new IllegalArgumentException("未找到该历史对话");
        return new SessionDetail(summary, store.listRecentMessages(id, 100), store.listProposalsForSession(id));
    }

    /** 按归属上下文键（如 job:boss:101）找回同对象最近对话，实现同一岗位续聊、切换岗位自动开新话题。 */
    @GetMapping("/sessions/by-context")
    public Map<String, Object> findSessionByContext(@RequestParam("scopeKey") String scopeKey) {
        SessionSummary summary = store.findLatestSessionByScopeKey(scopeKey);
        if (summary == null) {
            return Map.of("found", false);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", true);
        out.put("session", summary);
        out.put("messages", store.listRecentMessages(summary.id(), 100));
        out.put("proposals", store.listProposalsForSession(summary.id()));
        return out;
    }

    @DeleteMapping("/sessions/{id}")
    public Map<String, Object> deleteSession(@PathVariable String id) {
        store.deleteSession(id);
        return Map.of("success", true);
    }

    @PostMapping("/chat")
    public TurnResult chat(@RequestBody ChatRequest req) {
        return runtime.runTurn(req, null);
    }

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody ChatRequest req) {
        SseEmitter emitter = new SseEmitter(180_000L);
        String runId = UUID.randomUUID().toString();
        AiChatStreamClient.RequestCancelScope scope = new AiChatStreamClient.RequestCancelScope();
        activeRuns.put(runId, scope);

        Runnable cleanup = () -> {
            scope.cancel();
            activeRuns.remove(runId);
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());

        streamExecutor.submit(() -> {
            try (var ignored = scope.bindToCurrentThread()) {
                sendEvent(emitter, "start", Map.of("runId", runId));
                TurnResult result = runtime.runTurn(req, new AgentRuntimeService.TurnListener() {
                    @Override public void onTrace(ToolTrace trace) { sendEvent(emitter, "trace", trace); }
                    @Override public void onCard(AgentCard card) { sendEvent(emitter, "card", card); }
                    @Override public void onDelta(String text) { sendEvent(emitter, "delta", Map.of("text", text)); }
                });
                sendEvent(emitter, "done", result);
                emitter.complete();
            } catch (BudgetExceededException be) {
                sendEvent(emitter, "error", Map.of("code", "BUDGET_EXCEEDED", "message", be.getMessage()));
                emitter.complete();
            } catch (ConflictException ce) {
                sendEvent(emitter, "error", Map.of("code", "CONFLICT", "message", Objects.toString(ce.getMessage(), "当前正在维护，请稍后再试")));
                emitter.complete();
            } catch (IllegalArgumentException | IllegalStateException bad) {
                sendEvent(emitter, "error", Map.of("code", "BAD_REQUEST", "message", Objects.toString(bad.getMessage(), "请求无法处理")));
                emitter.complete();
            } catch (Exception e) {
                log.warn("参谋流式回复异常: {}", e.getMessage());
                sendEvent(emitter, "error", Map.of("code", "RUNTIME_ERROR",
                        "message", com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "参谋暂时无法回复，请稍后重试")));
                emitter.complete();
            } finally {
                activeRuns.remove(runId);
            }
        });
        return emitter;
    }

    @PostMapping("/chat/{runId}/cancel")
    public Map<String, Object> cancelRun(@PathVariable String runId) {
        AiChatStreamClient.RequestCancelScope scope = activeRuns.remove(runId);
        if (scope != null) scope.cancel();
        return Map.of("cancelled", scope != null);
    }

    @PostMapping("/proposals/{id}/confirm")
    public ProposalDto confirmProposal(@PathVariable String id, @RequestBody(required = false) Map<String, Object> overrides) {
        return proposals.confirm(id, overrides);
    }

    @PostMapping("/proposals/{id}/reject")
    public ProposalDto rejectProposal(@PathVariable String id) {
        return proposals.reject(id);
    }

    @PostMapping("/proposals/{id}/undo")
    public ProposalDto undoProposal(@PathVariable String id) {
        return proposals.undo(id);
    }

    /** C2: 用户确认记入岗位一手情报后，主动点击「重新评估这个岗位」才触发异步增量重评排队。 */
    @PostMapping("/proposals/{id}/reeval")
    public Map<String, Object> reevalProposal(@PathVariable String id) {
        return proposals.triggerReevalForAppliedIntel(id);
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody Map<String, Object> body) {
        if (body != null && body.get("dailyTokenBudget") instanceof Number n) {
            store.updateDailyTokenBudget(n.longValue());
        }
        if (body != null && body.get("agentEnabled") instanceof Boolean enabled) {
            store.updateAgentEnabled(enabled);
        }
        return Map.of(
                "dailyTokenBudget", store.dailyTokenBudget(),
                "agentEnabled", store.isAgentEnabled()
        );
    }

    /** 列出参谋当前生效模型及所有已启用渠道的可选模型，供输入框原地一键切换（绝不返回 API Key）。 */
    @GetMapping("/models")
    public Map<String, Object> listModels() {
        return buildModelPickerState();
    }

    /** 原地切换择栖参谋（AGENT_CHAT 场景）所用渠道与模型，保留既有容灾兜底配置。 */
    @PutMapping("/model")
    public Map<String, Object> switchModel(@RequestBody Map<String, Object> body) {
        if (routeResolver == null) {
            throw new IllegalArgumentException("模型路由服务尚未就绪，请在「设置 → 模型与服务」中配置模型");
        }
        boolean followPrimary = body != null && Boolean.TRUE.equals(body.get("followPrimary"));
        String requestedPid = body != null && body.get("providerId") != null
                ? String.valueOf(body.get("providerId")).trim() : "";
        String requestedModel = body != null && body.get("model") != null
                ? String.valueOf(body.get("model")).trim() : "";

        AiRoutingModels.SceneRouteDto existing = findAgentChatRoute();
        AiRoutingModels.SceneRouteItemRequest item = new AiRoutingModels.SceneRouteItemRequest();
        item.setSceneKey(AiRoutingModels.AiScene.AGENT_CHAT.name());
        if (existing != null) {
            item.setReasoningEffortOverride(existing.getReasoningEffortOverride());
            item.setFallbackMode(existing.getFallbackMode());
            item.setFallbackProviderId(existing.getFallbackProviderId());
            item.setFallbackModelOverride(existing.getFallbackModelOverride());
            item.setMaxTokensBudget(existing.getMaxTokensBudget());
        } else {
            item.setFallbackMode(AiRoutingModels.FallbackMode.OFF.name());
        }

        List<AiRoutingModels.ProviderSummaryDto> providers = routeResolver.listProviderSummaries();
        String nextEffectiveProviderId;
        String nextEffectiveModel;
        if (followPrimary) {
            item.setProviderId(null);
            item.setModelOverride(null);
            AiRoutingModels.ProviderSummaryDto primaryProvider = providers.stream()
                    .filter(p -> p.isEnabled() && p.isPrimary())
                    .findFirst()
                    .orElseGet(() -> providers.stream().filter(AiRoutingModels.ProviderSummaryDto::isEnabled).findFirst().orElse(null));
            nextEffectiveProviderId = primaryProvider != null ? primaryProvider.getId() : "";
            nextEffectiveModel = primaryProvider != null ? Objects.toString(primaryProvider.getDefaultModel(), "").trim() : "";
        } else {
            AiRoutingModels.ProviderSummaryDto chosen = providers.stream()
                    .filter(p -> p.isEnabled() && Objects.equals(p.getId(), requestedPid))
                    .findFirst()
                    .orElse(null);
            if (chosen == null) {
                throw new IllegalArgumentException("未找到该已启用的模型渠道，请刷新后重试");
            }
            String defaultModel = Objects.toString(chosen.getDefaultModel(), "").trim();
            String finalModel = requestedModel.isEmpty() ? defaultModel : requestedModel;
            if (finalModel.isEmpty()) {
                throw new IllegalArgumentException("请指定要切换的模型名称");
            }
            item.setProviderId(chosen.getId());
            item.setModelOverride(Objects.equals(finalModel, defaultModel) ? null : finalModel);
            nextEffectiveProviderId = chosen.getId();
            nextEffectiveModel = finalModel;
        }

        // 防自环死锁：原地切到当前的指定兜底目标时，自动清除该指定兜底，避免 saveSceneRoutes 报 400
        if (AiRoutingModels.FallbackMode.SPECIFIC.name().equalsIgnoreCase(item.getFallbackMode())
                && !nextEffectiveProviderId.isEmpty()
                && Objects.equals(nextEffectiveProviderId, item.getFallbackProviderId())) {
            AiRoutingModels.ProviderSummaryDto fbProvider = providers.stream()
                    .filter(p -> Objects.equals(p.getId(), item.getFallbackProviderId()))
                    .findFirst().orElse(null);
            String fbModel = item.getFallbackModelOverride() != null && !item.getFallbackModelOverride().isBlank()
                    ? item.getFallbackModelOverride().trim()
                    : (fbProvider != null ? Objects.toString(fbProvider.getDefaultModel(), "").trim() : "");
            if (Objects.equals(nextEffectiveModel, fbModel)) {
                item.setFallbackMode(AiRoutingModels.FallbackMode.OFF.name());
                item.setFallbackProviderId(null);
                item.setFallbackModelOverride(null);
            }
        }

        routeResolver.saveSceneRoutes(new AiRoutingModels.SaveSceneRoutesRequest(List.of(item)));
        return buildModelPickerState();
    }

    private AiRoutingModels.SceneRouteDto findAgentChatRoute() {
        if (routeResolver == null) return null;
        return routeResolver.listVisibleSceneRoutes().stream()
                .filter(r -> AiRoutingModels.AiScene.AGENT_CHAT.name().equals(r.getSceneKey()))
                .findFirst()
                .orElse(null);
    }

    private Map<String, Object> buildModelPickerState() {
        Map<String, Object> out = new LinkedHashMap<>();
        AiRoutingModels.SceneRouteDto route = findAgentChatRoute();
        boolean followPrimary = route == null
                || ((route.getProviderId() == null || route.getProviderId().isBlank())
                    && (route.getModelOverride() == null || route.getModelOverride().isBlank()));
        String activeProviderId = route != null ? Objects.toString(route.getEffectiveProviderId(), "") : "";
        String activeProviderName = route != null ? Objects.toString(route.getEffectiveProviderName(), "") : "";
        String activeModel = route != null && route.getEffectiveModel() != null && !route.getEffectiveModel().isBlank()
                ? route.getEffectiveModel().trim()
                : Objects.toString(runtime.activeModelName(), "");

        boolean activeSupportsVision = false;
        List<Map<String, Object>> providerItems = new ArrayList<>();
        if (routeResolver != null) {
            for (AiRoutingModels.ProviderSummaryDto p : routeResolver.listProviderSummaries()) {
                if (!p.isEnabled()) continue;
                LinkedHashSet<String> models = new LinkedHashSet<>();
                if (p.getDefaultModel() != null && !p.getDefaultModel().isBlank()) {
                    models.add(p.getDefaultModel().trim());
                }
                if (p.getCachedModels() != null) {
                    for (String m : p.getCachedModels()) {
                        if (m != null && !m.isBlank()) models.add(m.trim());
                    }
                }
                boolean providerVision = p.getCapabilities() != null && Boolean.TRUE.equals(p.getCapabilities().getSupportsVision());
                Map<String, AiRoutingModels.ModelMetaOverride> overrides = p.getModelMetaOverrides();
                List<String> visionModels = new ArrayList<>();
                for (String m : models) {
                    if (resolveModelVision(providerVision, overrides, m)) {
                        visionModels.add(m);
                    }
                }
                if (Objects.equals(p.getId(), activeProviderId)) {
                    activeSupportsVision = resolveModelVision(providerVision, overrides, activeModel);
                }
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("id", p.getId());
                pm.put("name", Objects.toString(p.getName(), p.getId()));
                pm.put("primary", p.isPrimary());
                pm.put("defaultModel", Objects.toString(p.getDefaultModel(), "").trim());
                pm.put("models", List.copyOf(models));
                pm.put("supportsVision", providerVision || !visionModels.isEmpty());
                pm.put("visionModels", List.copyOf(visionModels));
                providerItems.add(pm);
            }
        }
        out.put("followPrimary", followPrimary);
        out.put("activeProviderId", activeProviderId);
        out.put("activeProviderName", activeProviderName);
        out.put("activeModel", activeModel);
        out.put("activeSupportsVision", activeSupportsVision);
        out.put("providers", providerItems);
        return out;
    }

    private static boolean resolveModelVision(
            boolean providerDefault, Map<String, AiRoutingModels.ModelMetaOverride> overrides, String model
    ) {
        if (overrides != null && model != null && !model.isBlank()) {
            AiRoutingModels.ModelMetaOverride meta = overrides.get(model);
            if (meta != null && meta.getSupportsVision() != null) {
                return meta.getSupportsVision();
            }
        }
        return providerDefault;
    }

    private static void sendEvent(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
        } catch (Exception ignore) {}
    }

    /**
     * 本机临时提取并脱敏对话文档附件（支持 PDF / DOCX / TXT / MD）：
     * 绝不写入用户简历库，临时文件提取完毕即删除。
     */
    @PostMapping(value = "/attachments/extract", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ExtractedAttachmentDto extractAttachment(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要附带的文档文件");
        }
        if (file.getSize() > ResumeDocumentExtractor.MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("文档大小不能超过 10MB");
        }
        String rawName = Objects.toString(file.getOriginalFilename(), "文档.txt");
        String safeName = AgentRuntimeService.sanitizeAttachmentName(rawName, "文档");
        String suffix = safeName.contains(".") ? safeName.substring(safeName.lastIndexOf('.')) : ".tmp";
        if (suffix.length() > 10 || !suffix.matches("^\\.[A-Za-z0-9]+$")) {
            suffix = ".tmp";
        }
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("zeqi-agent-att-", suffix);
            file.transferTo(tempFile);
            ResumeDocumentExtractor.ExtractionResult extracted = documentExtractor.validateAndExtract(tempFile, safeName);
            String sanitized = AgentEgressSanitizer.sanitizeResume(extracted.rawText(), safeName);
            if (sanitized.isBlank()) {
                throw new IllegalArgumentException("未从该文档中提取到可读文字；如果是纯图片扫描件，可以直接截图粘贴到输入框让参谋看图。");
            }
            List<String> warnings = new ArrayList<>();
            if (extracted.warnings() != null) {
                warnings.addAll(extracted.warnings());
            }
            String clipped = sanitized;
            if (sanitized.codePointCount(0, sanitized.length()) > MAX_EXTRACTED_ATTACHMENT_CHARS) {
                clipped = AgentEgressSanitizer.clip(sanitized, MAX_EXTRACTED_ATTACHMENT_CHARS);
                warnings.add("文档较长，已自动截取前 " + MAX_EXTRACTED_ATTACHMENT_CHARS + " 字供参谋参考");
            }
            int charCount = clipped.codePointCount(0, clipped.length());
            return new ExtractedAttachmentDto(safeName, extracted.fileExt(), charCount, clipped, List.copyOf(warnings));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            log.warn("提取参谋附件文档失败: {}", e.getMessage());
            throw new IllegalArgumentException("文档读取失败，请确认文件未损坏且未加密后重试");
        } finally {
            if (tempFile != null) {
                try { Files.deleteIfExists(tempFile); } catch (IOException ignore) {}
            }
        }
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class, ConflictException.class, BudgetExceededException.class})
    public ResponseEntity<Map<String, String>> handleError(RuntimeException e) {
        int status = e instanceof ConflictException ? 409 : e instanceof BudgetExceededException ? 429 : 400;
        return ResponseEntity.status(status).body(Map.of("message", Objects.toString(e.getMessage(), "请求失败")));
    }
}
