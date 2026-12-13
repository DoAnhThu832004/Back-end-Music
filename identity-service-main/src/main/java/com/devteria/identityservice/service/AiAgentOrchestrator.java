package com.devteria.identityservice.service;

import com.devteria.identityservice.configuration.AiRouterProperties;
import com.devteria.identityservice.dto.response.PlayerActionDto;
import com.devteria.identityservice.dto.response.PlaylistProposalDto;
import com.devteria.identityservice.dto.response.SongCardDto;
import com.devteria.identityservice.enums.AgentStopReason;
import com.devteria.identityservice.enums.AiPersona;
import com.devteria.identityservice.enums.MessageStatus;
import com.devteria.identityservice.enums.ModelTier;
import com.devteria.identityservice.enums.SafetyBlockCategory;
import com.devteria.identityservice.exception.FirstTokenTimeoutException;
import com.devteria.identityservice.exception.UpstreamAiException;
import com.devteria.identityservice.util.GeminiSseParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Bộ điều phối Multi-Step Agent Loop cho Gemini Function Calling (Lớp 7 - Stage 2).
 * - Gọi Gemini bằng streamGenerateContent (SSE thật): chữ được đẩy xuống client ngay khi Gemini sinh ra.
 * - Tối đa MAX_TOOL_ITERATIONS vòng; vòng cuối bỏ tools để buộc model trả lời.
 * - Chặn gọi lặp cùng tool + cùng tham số (REPEATED_TOOL_CALL).
 * - Mọi lượt kết thúc đều có AgentStopReason (lưu DB, gửi client, metric ai.agent.stop).
 * - Tracing qua Micrometer Observation: ai.agent.turn > ai.llm.call / ai.tool.call (thuộc tính gen_ai.*).
 * - Model Routing + Resilience4j Circuit Breaker + First-Token Watchdog.
 * - Chỉ fallback khi chưa có tool side-effect và chưa đẩy chữ nào xuống client.
 */
@Service
@Slf4j
public class AiAgentOrchestrator {

    public static final int MAX_TOOL_ITERATIONS = 3;
    /** Một cặp (tool, tham số) chỉ được thực thi tối đa bấy nhiêu lần trong một lượt. */
    public static final int MAX_IDENTICAL_TOOL_CALLS = 1;
    static final String EMPTY_TEXT_WITH_RESULTS = "Mình tìm được mấy bài này cho bạn nè 🎵";
    private static final int MAX_TRACE_ATTRIBUTE_CHARS = 300;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final RestClient geminiRestClient;
    private final RestClient geminiStreamRestClient;
    private final ObjectMapper objectMapper;
    private final GeminiToolDeclarationFactory toolDeclarationFactory;
    private final MusicToolExecutor musicToolExecutor;
    private final ExecutorService aiStreamingExecutor;
    private final Semaphore aiStreamingSemaphore;
    private final ModelRouterService modelRouterService;
    private final AiRouterProperties routerProperties;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final MeterRegistry meterRegistry;
    private final CanCacheEvaluator canCacheEvaluator;
    private final TelemetryService telemetryService;
    private final ObservationRegistry observationRegistry;

    @Value("${gemini.api-key:}")
    private String apiKey;

    @Value("${gemini.model:gemini-3.5-flash-lite}")
    private String model;

    public record AgentTurnResult(
            String fullText,
            int totalTokens,
            MessageStatus status,
            List<SongCardDto> suggestedSongs,
            PlayerActionDto playerAction,
            PlaylistProposalDto playlistProposal,
            String errorMessage,
            boolean usedPersonalTool,
            boolean usedTrendingSongsTool,
            boolean wasFallbackTriggered,
            boolean degradedByBreaker,
            String actualModelUsed,
            AgentStopReason stopReason
    ) {
        public AgentTurnResult(
                String fullText,
                int totalTokens,
                MessageStatus status,
                List<SongCardDto> suggestedSongs,
                PlayerActionDto playerAction,
                PlaylistProposalDto playlistProposal,
                String errorMessage,
                boolean usedPersonalTool,
                boolean usedTrendingSongsTool,
                boolean wasFallbackTriggered,
                boolean degradedByBreaker,
                String actualModelUsed
        ) {
            this(fullText, totalTokens, status, suggestedSongs, playerAction, playlistProposal, errorMessage,
                    usedPersonalTool, usedTrendingSongsTool, wasFallbackTriggered, degradedByBreaker, actualModelUsed, null);
        }

        public AgentTurnResult(
                String fullText,
                int totalTokens,
                MessageStatus status,
                List<SongCardDto> suggestedSongs,
                PlayerActionDto playerAction,
                PlaylistProposalDto playlistProposal,
                String errorMessage
        ) {
            this(fullText, totalTokens, status, suggestedSongs, playerAction, playlistProposal, errorMessage, false, false, false, false, "gemini-3.5-flash-lite");
        }

        public AgentTurnResult(
                String fullText,
                int totalTokens,
                MessageStatus status,
                List<SongCardDto> suggestedSongs,
                PlayerActionDto playerAction,
                PlaylistProposalDto playlistProposal,
                String errorMessage,
                boolean usedPersonalTool,
                boolean wasFallbackTriggered,
                boolean degradedByBreaker,
                String actualModelUsed
        ) {
            this(fullText, totalTokens, status, suggestedSongs, playerAction, playlistProposal, errorMessage, usedPersonalTool, false, wasFallbackTriggered, degradedByBreaker, actualModelUsed);
        }

        public AgentTurnResult withStopReason(AgentStopReason reason) {
            return new AgentTurnResult(fullText, totalTokens, status, suggestedSongs, playerAction, playlistProposal, errorMessage,
                    usedPersonalTool, usedTrendingSongsTool, wasFallbackTriggered, degradedByBreaker, actualModelUsed, reason);
        }

        public static AgentTurnResult forCacheHit(String text, List<SongCardDto> songs) {
            return new AgentTurnResult(
                    text, 0, MessageStatus.COMPLETE, songs != null ? songs : Collections.emptyList(),
                    null, null, null, false, false, false, false, "semantic-cache"
            );
        }

        public static AgentTurnResult failed(String errorCode) {
            return new AgentTurnResult("", 0, MessageStatus.FAILED, Collections.emptyList(), null, null, errorCode, false, false, false, false, "none");
        }

        public static AgentTurnResult interrupted(String fullText, int totalTokens, String errorMessage) {
            MessageStatus status = (fullText != null && !fullText.isBlank()) ? MessageStatus.INTERRUPTED : MessageStatus.FAILED;
            return new AgentTurnResult(fullText != null ? fullText : "", totalTokens, status, Collections.emptyList(), null, null, errorMessage, false, false, false, false, "unknown");
        }

        public static AgentTurnResult success(
                String fullText, int totalTokens, List<SongCardDto> songs,
                PlayerActionDto playerAction, PlaylistProposalDto proposal,
                String modelUsed, boolean usedPersonalTool, boolean usedTrendingSongsTool,
                boolean wasFallbackTriggered, boolean degradedByBreaker) {
            return new AgentTurnResult(
                    fullText, totalTokens, MessageStatus.COMPLETE, songs, playerAction, proposal, null,
                    usedPersonalTool, usedTrendingSongsTool, wasFallbackTriggered, degradedByBreaker, modelUsed
            );
        }

        public static AgentTurnResult success(
                String fullText, int totalTokens, List<SongCardDto> songs,
                PlayerActionDto playerAction, PlaylistProposalDto proposal,
                String modelUsed, boolean usedPersonalTool, boolean wasFallbackTriggered, boolean degradedByBreaker) {
            return success(fullText, totalTokens, songs, playerAction, proposal, modelUsed, usedPersonalTool, false, wasFallbackTriggered, degradedByBreaker);
        }

        /**
         * Tiêu chuẩn Bước 8: Kiểm định điều kiện an toàn để lưu vào Semantic Cache (W-TinyLFU)
         * - Chỉ lưu khi lượt hội thoại hoàn tất thành công (COMPLETE)
         * - KHÔNG chứa thông tin cá nhân hóa (!usedPersonalTool)
         * - KHÔNG chứa thông tin biến động nhanh (!usedTrendingSongsTool)
         * - KHÔNG bị kích hoạt fallback (!wasFallbackTriggered)
         * - KHÔNG bị ngắt mạch / hạ cấp (!degradedByBreaker)
         * - KHÔNG chứa side-effect actions (playerAction == null && playlistProposal == null)
         */
        public boolean canSaveToSemanticCache() {
            return status == MessageStatus.COMPLETE
                    && !usedPersonalTool
                    && !usedTrendingSongsTool
                    && !wasFallbackTriggered
                    && !degradedByBreaker
                    && playerAction == null
                    && playlistProposal == null;
        }
    }

    public AiAgentOrchestrator(
            @Qualifier("geminiRestClient") RestClient geminiRestClient,
            @Qualifier("geminiStreamRestClient") RestClient geminiStreamRestClient,
            ObjectMapper objectMapper,
            GeminiToolDeclarationFactory toolDeclarationFactory,
            MusicToolExecutor musicToolExecutor,
            @Qualifier("aiStreamingExecutor") ExecutorService aiStreamingExecutor,
            @Qualifier("aiStreamingSemaphore") Semaphore aiStreamingSemaphore) {
        this(
                geminiRestClient,
                geminiStreamRestClient,
                objectMapper,
                toolDeclarationFactory,
                musicToolExecutor,
                aiStreamingExecutor,
                aiStreamingSemaphore,
                new ModelRouterService(new AiRouterProperties(), CircuitBreakerRegistry.ofDefaults(), null),
                new AiRouterProperties(),
                CircuitBreakerRegistry.ofDefaults(),
                null
        );
    }

    public AiAgentOrchestrator(
            @Qualifier("geminiRestClient") RestClient geminiRestClient,
            @Qualifier("geminiStreamRestClient") RestClient geminiStreamRestClient,
            ObjectMapper objectMapper,
            GeminiToolDeclarationFactory toolDeclarationFactory,
            MusicToolExecutor musicToolExecutor,
            @Qualifier("aiStreamingExecutor") ExecutorService aiStreamingExecutor,
            @Qualifier("aiStreamingSemaphore") Semaphore aiStreamingSemaphore,
            ModelRouterService modelRouterService,
            AiRouterProperties routerProperties,
            CircuitBreakerRegistry circuitBreakerRegistry,
            MeterRegistry meterRegistry) {
        this(
                geminiRestClient,
                geminiStreamRestClient,
                objectMapper,
                toolDeclarationFactory,
                musicToolExecutor,
                aiStreamingExecutor,
                aiStreamingSemaphore,
                modelRouterService,
                routerProperties,
                circuitBreakerRegistry,
                meterRegistry,
                new CanCacheEvaluator(),
                new TelemetryService(meterRegistry)
        );
    }

    public AiAgentOrchestrator(
            RestClient geminiRestClient,
            RestClient geminiStreamRestClient,
            ObjectMapper objectMapper,
            GeminiToolDeclarationFactory toolDeclarationFactory,
            MusicToolExecutor musicToolExecutor,
            ExecutorService aiStreamingExecutor,
            Semaphore aiStreamingSemaphore,
            ModelRouterService modelRouterService,
            AiRouterProperties routerProperties,
            CircuitBreakerRegistry circuitBreakerRegistry,
            MeterRegistry meterRegistry,
            CanCacheEvaluator canCacheEvaluator,
            TelemetryService telemetryService) {
        this(geminiRestClient, geminiStreamRestClient, objectMapper, toolDeclarationFactory, musicToolExecutor,
                aiStreamingExecutor, aiStreamingSemaphore, modelRouterService, routerProperties, circuitBreakerRegistry,
                meterRegistry, canCacheEvaluator, telemetryService, null);
    }

    @Autowired
    public AiAgentOrchestrator(
            @Qualifier("geminiRestClient") RestClient geminiRestClient,
            @Qualifier("geminiStreamRestClient") RestClient geminiStreamRestClient,
            ObjectMapper objectMapper,
            GeminiToolDeclarationFactory toolDeclarationFactory,
            MusicToolExecutor musicToolExecutor,
            @Qualifier("aiStreamingExecutor") ExecutorService aiStreamingExecutor,
            @Qualifier("aiStreamingSemaphore") Semaphore aiStreamingSemaphore,
            ModelRouterService modelRouterService,
            AiRouterProperties routerProperties,
            CircuitBreakerRegistry circuitBreakerRegistry,
            @Autowired(required = false) MeterRegistry meterRegistry,
            @Autowired(required = false) CanCacheEvaluator canCacheEvaluator,
            @Autowired(required = false) TelemetryService telemetryService,
            @Autowired(required = false) ObservationRegistry observationRegistry) {
        this.geminiRestClient = geminiRestClient;
        this.geminiStreamRestClient = geminiStreamRestClient != null ? geminiStreamRestClient : geminiRestClient;
        this.objectMapper = objectMapper;
        this.toolDeclarationFactory = toolDeclarationFactory;
        this.musicToolExecutor = musicToolExecutor;
        this.aiStreamingExecutor = aiStreamingExecutor != null ? aiStreamingExecutor : Executors.newVirtualThreadPerTaskExecutor();
        this.aiStreamingSemaphore = aiStreamingSemaphore != null ? aiStreamingSemaphore : new Semaphore(50);
        this.modelRouterService = modelRouterService;
        this.routerProperties = routerProperties != null ? routerProperties : new AiRouterProperties();
        this.circuitBreakerRegistry = circuitBreakerRegistry != null ? circuitBreakerRegistry : CircuitBreakerRegistry.ofDefaults();
        this.meterRegistry = meterRegistry;
        this.canCacheEvaluator = canCacheEvaluator != null ? canCacheEvaluator : new CanCacheEvaluator();
        this.telemetryService = telemetryService != null ? telemetryService : new TelemetryService(meterRegistry);
        this.observationRegistry = observationRegistry != null ? observationRegistry : ObservationRegistry.NOOP;
    }

    /**
     * Quá tải 6 tham số để tương thích ngược với các caller cũ và unit test cũ.
     */
    public void orchestrateTurn(
            String currentUsername,
            String userRawPrompt,
            List<Map<String, Object>> initialContents,
            String systemInstruction,
            SseEmitter emitter,
            Consumer<AgentTurnResult> onCompleteCallback) {
        orchestrateTurn(
                currentUsername,
                userRawPrompt,
                initialContents,
                systemInstruction,
                AiPersona.GENZ_DJ,
                null,
                false,
                emitter,
                onCompleteCallback
        );
    }

    /**
     * Điều phối toàn bộ một lượt tương tác Agentic Chat trên luồng SSE kèm Model Routing & Breaker Lifecycle.
     */
    public void orchestrateTurn(
            String currentUsername,
            String userRawPrompt,
            List<Map<String, Object>> initialContents,
            String systemInstruction,
            AiPersona currentPersona,
            String currentSongId,
            boolean hasPriorHistory,
            SseEmitter emitter,
            Consumer<AgentTurnResult> onCompleteCallback) {

        aiStreamingExecutor.submit(() -> {
            boolean acquired = false;
            ScheduledExecutorService heartbeatScheduler = null;
            AtomicBoolean isFinished = new AtomicBoolean(false);
            AgentStopReason stopReason = null;

            Observation turnObservation = Observation.createNotStarted("ai.agent.turn", observationRegistry)
                    .contextualName("agent turn")
                    .lowCardinalityKeyValue("gen_ai.system", "gemini")
                    .lowCardinalityKeyValue("ai.persona", currentPersona != null ? currentPersona.name() : "NONE")
                    .highCardinalityKeyValue("ai.prompt.length", String.valueOf(userRawPrompt != null ? userRawPrompt.length() : 0))
                    .start();
            Observation.Scope turnScope = turnObservation.openScope();

            // 0. Đánh giá khả năng Cache & Ghi nhận Telemetry (Bước đệm Giai đoạn 3)
            CacheEvaluationResult cacheEvalResult = null;
            if (canCacheEvaluator != null) {
                try {
                    cacheEvalResult = canCacheEvaluator.evaluate(userRawPrompt, currentSongId, hasPriorHistory);
                    if (telemetryService != null) {
                        telemetryService.recordPromptTelemetry(currentUsername, userRawPrompt, currentPersona, cacheEvalResult);
                    }
                } catch (Exception e) {
                    log.warn("[Agent Orchestrator] Fail-safe: Lỗi khi đánh giá Cache / Telemetry: {}", e.getMessage());
                }
            }

            // 1. Phân làn mô hình (Routing Decision)
            RoutingDecision routingDecision = modelRouterService.resolveDecision(userRawPrompt, currentPersona);
            String currentTargetModel = routingDecision.targetModel();
            boolean degradedByBreaker = routingDecision.degradedByBreaker();
            boolean wasFallbackTriggered = false;
            boolean usedPersonalTool = false;
            boolean usedTrendingSongsTool = false;
            boolean hasSideEffectToolExecuted = false;

            // 2. Quản lý Permit cho Reasoning Tier
            CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(ModelRouterService.CIRCUIT_BREAKER_INSTANCE);
            boolean permitAcquired = false;
            AtomicBoolean resultRecorded = new AtomicBoolean(false);
            long permitStartNs = System.nanoTime();

            if (routingDecision.tier() == ModelTier.REASONING_TIER) {
                if (!circuitBreaker.tryAcquirePermission()) {
                    log.warn("[Agent Orchestrator] Circuit Breaker không cấp permit. Hạ cấp tức thì sang {}", routerProperties.getFastTierModel());
                    currentTargetModel = routerProperties.getFastTierModel();
                    degradedByBreaker = true;
                } else {
                    permitAcquired = true;
                }
            }

            // Trạng thái theo lượt (Turn State)
            Set<String> turnAllowedSongIds = new HashSet<>();
            Map<String, SongCardDto> retrievedSongsMap = new LinkedHashMap<>();
            List<SongCardDto> suggestedSongsList = new ArrayList<>();
            PlayerActionDto resolvedPlayerAction = null;
            PlaylistProposalDto resolvedPlaylistProposal = null;
            Map<String, Integer> toolCallCounts = new HashMap<>();
            boolean repeatDetected = false;
            boolean forceFinalAnswer = false;

            StringBuilder fullTextBuilder = new StringBuilder();
            int totalTokens = 0;

            try {
                acquired = aiStreamingSemaphore.tryAcquire(5, TimeUnit.SECONDS);
                if (!acquired) {
                    log.warn("[Agent Orchestrator] Đạt giới hạn luồng đồng thời. Từ chối.");
                    stopReason = AgentStopReason.SERVER_BUSY;
                    sendErrorPacket(emitter, "AI_SERVER_BUSY");
                    if (onCompleteCallback != null) {
                        onCompleteCallback.accept(AgentTurnResult.failed("AI_SERVER_BUSY").withStopReason(stopReason));
                    }
                    emitter.complete();
                    return;
                }

                // Heartbeat mỗi 15 giây
                heartbeatScheduler = Executors.newSingleThreadScheduledExecutor();
                heartbeatScheduler.scheduleAtFixedRate(() -> {
                    if (!isFinished.get()) {
                        try {
                            emitter.send(SseEmitter.event().comment("heartbeat"));
                        } catch (Exception ignored) {}
                    }
                }, 15, 15, TimeUnit.SECONDS);

                // Khởi tạo multi-turn contents
                List<Map<String, Object>> contents = new ArrayList<>(initialContents);
                List<Map<String, Object>> tools = toolDeclarationFactory.buildToolDeclarations();

                int currentIteration = 0;

                while (stopReason == null && currentIteration < MAX_TOOL_ITERATIONS) {
                    currentIteration++;
                    boolean toolsOffered = currentIteration < MAX_TOOL_ITERATIONS && !forceFinalAnswer;
                    log.info("[Agent Orchestrator] Bắt đầu Iteration {}/{}, Model={}, toolsOffered={}",
                            currentIteration, MAX_TOOL_ITERATIONS, currentTargetModel, toolsOffered);

                    Map<String, Object> requestPayload = new LinkedHashMap<>();
                    if (systemInstruction != null && !systemInstruction.isBlank()) {
                        requestPayload.put("system_instruction", Map.of(
                                "parts", List.of(Map.of("text", systemInstruction))
                        ));
                    }
                    requestPayload.put("contents", contents);
                    if (toolsOffered) {
                        requestPayload.put("tools", tools);
                    }

                    Map<String, Object> generationConfig = new LinkedHashMap<>();
                    generationConfig.put("temperature", 0.7);
                    generationConfig.put("maxOutputTokens", 800);
                    requestPayload.put("generationConfig", generationConfig);

                    String requestJson = objectMapper.writeValueAsString(requestPayload);
                    boolean needsSeparator = fullTextBuilder.length() > 0;

                    LlmStream llm = new LlmStream(needsSeparator);
                    try {
                        streamLlmCall(currentTargetModel, requestJson, llm, emitter, turnObservation, currentIteration);
                    } catch (Exception callEx) {
                        log.error("[Agent Orchestrator] Lỗi khi gọi Gemini (Model={}): {}", currentTargetModel, callEx.getMessage());
                        countClientErrors(callEx);

                        // Phân biệt lỗi Client Abort
                        if (isClientAbort(callEx)) {
                            if (permitAcquired && !resultRecorded.get()) {
                                circuitBreaker.releasePermission();
                                resultRecorded.set(true);
                            }
                            throw callEx;
                        }

                        // Bọc lỗi upstream vào UpstreamAiException để đảm bảo Resilience4j record-exceptions ghi nhận
                        UpstreamAiException upstreamEx = (callEx instanceof UpstreamAiException u)
                                ? u
                                : new UpstreamAiException("Lỗi giao tiếp upstream Gemini: " + callEx.getMessage(), callEx);

                        if (permitAcquired && !resultRecorded.get()) {
                            circuitBreaker.onError(System.nanoTime() - permitStartNs, TimeUnit.NANOSECONDS, upstreamEx);
                            resultRecorded.set(true);
                        }

                        // Chỉ fallback khi: chưa chạy tool side-effect, chưa đẩy chữ nào xuống client (tránh lặp chữ),
                        // chưa fallback lần nào và đang ở Reasoning Tier.
                        boolean noTextSentYet = fullTextBuilder.length() == 0 && !llm.emittedText;
                        if (!hasSideEffectToolExecuted && noTextSentYet && !wasFallbackTriggered
                                && routingDecision.tier() == ModelTier.REASONING_TIER) {
                            log.warn("[Agent Orchestrator] Kích hoạt Fallback từ {} sang {}", currentTargetModel, routerProperties.getFastTierModel());
                            wasFallbackTriggered = true;
                            String fromModel = currentTargetModel;
                            currentTargetModel = routerProperties.getFastTierModel();
                            if (meterRegistry != null) {
                                meterRegistry.counter("ai.router.fallbacks", "from", fromModel, "to", currentTargetModel).increment();
                            }
                            llm = new LlmStream(false);
                            streamLlmCall(currentTargetModel, requestJson, llm, emitter, turnObservation, currentIteration);
                        } else {
                            if (hasSideEffectToolExecuted) {
                                log.error("[Agent Orchestrator] Công cụ side-effect (player/playlist) đã thực thi, CẤM fallback sang mô hình khác. Dừng an toàn với AI_SERVER_BUSY.");
                                stopReason = AgentStopReason.SERVER_BUSY;
                                sendErrorPacket(emitter, "AI_SERVER_BUSY");
                                if (onCompleteCallback != null) {
                                    onCompleteCallback.accept(AgentTurnResult.failed("AI_SERVER_BUSY").withStopReason(stopReason));
                                }
                                return;
                            }
                            throw upstreamEx;
                        }
                    }

                    // Cộng dồn token của MỌI lần gọi trong lượt (mỗi vòng lặp là một request tính tiền riêng)
                    totalTokens += llm.totalTokens;
                    fullTextBuilder.append(llm.text);

                    boolean safetyBlocked = recordSafetySignals(llm);

                    if (llm.functionCalls.isEmpty()) {
                        if (llm.text.isEmpty()) {
                            stopReason = safetyBlocked ? AgentStopReason.SAFETY_BLOCKED : AgentStopReason.EMPTY_RESPONSE;
                        } else if (repeatDetected) {
                            stopReason = AgentStopReason.REPEATED_TOOL_CALL;
                        } else if (!toolsOffered && currentIteration >= MAX_TOOL_ITERATIONS) {
                            stopReason = AgentStopReason.MAX_ITERATIONS;
                        } else {
                            stopReason = AgentStopReason.FINAL_ANSWER;
                        }
                        continue;
                    }

                    // 3. Có một hoặc nhiều Function Calls (song song)
                    log.info("[Agent Orchestrator] Nhận được {} function call(s) từ Gemini", llm.functionCalls.size());

                    Map<String, Object> modelTurnBlock = new LinkedHashMap<>();
                    modelTurnBlock.put("role", "model");
                    modelTurnBlock.put("parts", llm.modelParts);
                    contents.add(modelTurnBlock);

                    // 4. Thực thi từng Function Call và thu thập Function Responses
                    List<Map<String, Object>> functionResponseParts = new ArrayList<>();

                    for (JsonNode fc : llm.functionCalls) {
                        String toolName = fc.path("name").asText("");
                        Map<String, Object> args = fc.path("args").isObject()
                                ? objectMapper.convertValue(fc.path("args"), MAP_TYPE)
                                : new HashMap<>();
                        String argsJson = canonicalJson(args);

                        Observation toolObservation = Observation.createNotStarted("ai.tool.call", observationRegistry)
                                .parentObservation(turnObservation)
                                .contextualName("execute_tool " + toolName)
                                .lowCardinalityKeyValue("gen_ai.operation.name", "execute_tool")
                                .lowCardinalityKeyValue("gen_ai.tool.name", toolName)
                                .highCardinalityKeyValue("gen_ai.tool.call.arguments", truncate(argsJson))
                                .start();
                        try {
                            // Chặn gọi lặp: cùng tool + cùng tham số trong cùng một lượt
                            int callCount = toolCallCounts.merge(toolName + "|" + argsJson, 1, Integer::sum);
                            if (callCount > MAX_IDENTICAL_TOOL_CALLS) {
                                repeatDetected = true;
                                forceFinalAnswer = true;
                                log.warn("[Agent Orchestrator] Model gọi lặp tool '{}' với cùng tham số {} -> chặn và buộc trả lời.", toolName, argsJson);
                                if (meterRegistry != null) {
                                    meterRegistry.counter("ai.agent.repeated_tool_calls", "tool", toolName).increment();
                                }
                                toolObservation.lowCardinalityKeyValue("ai.tool.status", "REPEAT_BLOCKED");
                                functionResponseParts.add(Map.of("functionResponse", Map.of(
                                        "name", toolName,
                                        "response", Map.of(
                                                "status", "REJECTED",
                                                "reason", "Công cụ này đã được gọi với đúng tham số này trong lượt hiện tại. Hãy trả lời người dùng bằng kết quả đã có, không gọi lại."
                                        )
                                )));
                                continue;
                            }

                            if (GeminiToolDeclarationFactory.TOOL_TRIGGER_PLAYER_ACTION.equals(toolName)
                                    || GeminiToolDeclarationFactory.TOOL_PROPOSE_AI_PLAYLIST.equals(toolName)) {
                                hasSideEffectToolExecuted = true;
                            }
                            if (GeminiToolDeclarationFactory.TOOL_GET_USER_RECOMMENDATIONS.equals(toolName)) {
                                usedPersonalTool = true;
                            }
                            if (GeminiToolDeclarationFactory.TOOL_GET_TOP_TRENDING.equals(toolName)) {
                                usedTrendingSongsTool = true;
                            }

                            // Bắn sự kiện tool_status xuống client
                            sendToolStatusEvent(emitter, toolName);

                            // Thực thi Tool an toàn qua MusicToolExecutor
                            MusicToolExecutor.ToolExecutionResult execResult = musicToolExecutor.executeTool(
                                    toolName, args, currentUsername, userRawPrompt,
                                    turnAllowedSongIds, retrievedSongsMap
                            );

                            if (execResult.playerAction() != null) {
                                resolvedPlayerAction = execResult.playerAction();
                            }
                            if (execResult.playlistProposal() != null) {
                                resolvedPlaylistProposal = execResult.playlistProposal();
                                // Lưu thẳng chỉ khi CÂU CỦA NGƯỜI DÙNG đã yêu cầu rõ, không tin vào quyết định của model
                                resolvedPlaylistProposal.setAutoSave(
                                        PlaylistSaveIntentDetector.isExplicitSaveRequest(userRawPrompt));
                            }
                            int newSongs = 0;
                            if (execResult.newSuggestedSongs() != null) {
                                for (SongCardDto sc : execResult.newSuggestedSongs()) {
                                    if (suggestedSongsList.stream().noneMatch(x -> x.getId().equals(sc.getId()))) {
                                        suggestedSongsList.add(sc);
                                        newSongs++;
                                    }
                                }
                            }

                            Map<String, Object> payload = execResult.responsePayload();
                            String toolStatus = payload.containsKey("error") ? "ERROR"
                                    : String.valueOf(payload.getOrDefault("status", "OK"));
                            toolObservation.lowCardinalityKeyValue("ai.tool.status", toolStatus);
                            toolObservation.highCardinalityKeyValue("ai.tool.result.songs", String.valueOf(newSongs));

                            functionResponseParts.add(Map.of(
                                    "functionResponse", Map.of(
                                            "name", toolName,
                                            "response", payload
                                    )
                            ));
                        } finally {
                            toolObservation.stop();
                        }
                    }

                    // Thêm turn kết quả tool vào contents cho iteration sau
                    Map<String, Object> functionTurnBlock = new LinkedHashMap<>();
                    functionTurnBlock.put("role", "user");
                    functionTurnBlock.put("parts", functionResponseParts);
                    contents.add(functionTurnBlock);
                }

                if (stopReason == null) {
                    stopReason = AgentStopReason.MAX_ITERATIONS;
                }

                // Ghi nhận Breaker onSuccess nếu đang giữ permit
                if (permitAcquired && !resultRecorded.get()) {
                    circuitBreaker.onSuccess(System.nanoTime() - permitStartNs, TimeUnit.NANOSECONDS);
                    resultRecorded.set(true);
                }

                boolean hasStructuredResult = !suggestedSongsList.isEmpty() || resolvedPlayerAction != null || resolvedPlaylistProposal != null;
                if (fullTextBuilder.toString().isBlank()) {
                    if (!hasStructuredResult) {
                        // Không có chữ, không có kết quả: báo lỗi rõ ràng thay vì COMPLETE rỗng
                        String errorCode = stopReason == AgentStopReason.SAFETY_BLOCKED ? "AI_SAFETY_BLOCKED" : "AI_EMPTY_RESPONSE";
                        log.warn("[Agent Orchestrator] Lượt kết thúc không có nội dung: stopReason={}", stopReason);
                        sendErrorPacket(emitter, errorCode);
                        if (onCompleteCallback != null) {
                            AgentTurnResult failed = new AgentTurnResult("", totalTokens, MessageStatus.FAILED, Collections.emptyList(),
                                    null, null, errorCode, usedPersonalTool, usedTrendingSongsTool, wasFallbackTriggered,
                                    degradedByBreaker, currentTargetModel, stopReason);
                            onCompleteCallback.accept(failed);
                        }
                        return;
                    }
                    // Có bài hát / hành động nhưng model không viết gì: thêm một câu mặc định
                    sendTextDelta(emitter, EMPTY_TEXT_WITH_RESULTS);
                    fullTextBuilder.append(EMPTY_TEXT_WITH_RESULTS);
                }

                // 5. Kết thúc lượt: Gửi gói tin hoàn tất (Complete Packet)
                if (!isFinished.get()) {
                    Map<String, Object> completePacket = new LinkedHashMap<>();
                    completePacket.put("delta", "");
                    completePacket.put("done", true);
                    completePacket.put("status", "COMPLETE");
                    completePacket.put("totalTokens", totalTokens);
                    completePacket.put("stopReason", stopReason.name());
                    completePacket.put("suggestedSongs", suggestedSongsList);
                    completePacket.put("playerAction", resolvedPlayerAction);
                    completePacket.put("playlistProposal", resolvedPlaylistProposal);

                    String completeJson = objectMapper.writeValueAsString(completePacket);
                    emitter.send(SseEmitter.event().data(completeJson));
                    emitter.complete();

                    log.info("[Agent Orchestrator] Hoàn tất lượt Agent: model={}, tokens={}, songs={}, stopReason={}",
                            currentTargetModel, totalTokens, suggestedSongsList.size(), stopReason);

                    if (onCompleteCallback != null) {
                        onCompleteCallback.accept(AgentTurnResult.success(
                                fullTextBuilder.toString(),
                                totalTokens,
                                suggestedSongsList,
                                resolvedPlayerAction,
                                resolvedPlaylistProposal,
                                currentTargetModel,
                                usedPersonalTool,
                                usedTrendingSongsTool,
                                wasFallbackTriggered,
                                degradedByBreaker
                        ).withStopReason(stopReason));
                    }
                }

            } catch (Exception e) {
                log.error("[Agent Orchestrator] Lỗi trong vòng lặp Agent: {}", e.getMessage(), e);
                turnObservation.error(e);

                if (isClientAbort(e)) {
                    stopReason = AgentStopReason.CLIENT_ABORT;
                    if (permitAcquired && !resultRecorded.get()) {
                        circuitBreaker.releasePermission();
                        resultRecorded.set(true);
                    }
                } else {
                    stopReason = hasCause(e, FirstTokenTimeoutException.class)
                            ? AgentStopReason.FIRST_TOKEN_TIMEOUT
                            : AgentStopReason.UPSTREAM_ERROR;
                    if (permitAcquired && !resultRecorded.get()) {
                        UpstreamAiException upstreamEx = (e instanceof UpstreamAiException u)
                                ? u
                                : new UpstreamAiException("Lỗi giao tiếp upstream Gemini: " + e.getMessage(), e);
                        circuitBreaker.onError(System.nanoTime() - permitStartNs, TimeUnit.NANOSECONDS, upstreamEx);
                        resultRecorded.set(true);
                    }
                }

                sendErrorPacket(emitter, "AI_STREAM_INTERRUPTED");

                if (onCompleteCallback != null) {
                    onCompleteCallback.accept(new AgentTurnResult(
                            fullTextBuilder.toString(),
                            totalTokens,
                            (fullTextBuilder.length() > 0) ? MessageStatus.INTERRUPTED : MessageStatus.FAILED,
                            suggestedSongsList,
                            resolvedPlayerAction,
                            resolvedPlaylistProposal,
                            e.getMessage(),
                            usedPersonalTool,
                            usedTrendingSongsTool,
                            wasFallbackTriggered,
                            degradedByBreaker,
                            currentTargetModel,
                            stopReason
                    ));
                }
            } finally {
                if (permitAcquired && !resultRecorded.get()) {
                    circuitBreaker.releasePermission();
                    resultRecorded.set(true);
                }
                isFinished.set(true);
                if (heartbeatScheduler != null) {
                    heartbeatScheduler.shutdownNow();
                }
                if (acquired) {
                    aiStreamingSemaphore.release();
                }
                String reasonTag = stopReason != null ? stopReason.name() : "UNKNOWN";
                if (meterRegistry != null) {
                    meterRegistry.counter("ai.agent.stop", "reason", reasonTag).increment();
                }
                turnObservation.lowCardinalityKeyValue("ai.stop_reason", reasonTag);
                turnObservation.lowCardinalityKeyValue("gen_ai.request.model", currentTargetModel);
                turnObservation.highCardinalityKeyValue("gen_ai.usage.total_tokens", String.valueOf(totalTokens));
                turnScope.close();
                turnObservation.stop();
            }
        });
    }

    /**
     * Trạng thái của một lần gọi streamGenerateContent.
     */
    private static final class LlmStream {
        final List<Map<String, Object>> modelParts = new ArrayList<>();
        final List<JsonNode> functionCalls = new ArrayList<>();
        final StringBuilder text = new StringBuilder();
        final CompletableFuture<Void> firstChunk = new CompletableFuture<>();
        final AtomicBoolean abandoned = new AtomicBoolean(false);
        final boolean prefixSeparator;
        volatile InputStream body;
        volatile boolean emittedText;
        int totalTokens;
        String promptBlockReason;
        String finishReason;

        LlmStream(boolean prefixSeparator) {
            this.prefixSeparator = prefixSeparator;
        }

        void abandon() {
            abandoned.set(true);
            InputStream in = body;
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {}
            }
        }
    }

    /** Client đã đóng kết nối SSE: dừng đọc Gemini để không tốn thêm token. */
    static final class ClientDisconnectedException extends RuntimeException {
        ClientDisconnectedException(Throwable cause) {
            super("Client đã ngắt kết nối SSE", cause);
        }
    }

    /** Luồng đọc đã bị bỏ (watchdog timeout / fallback): không được đẩy thêm chữ xuống client. */
    private static final class StreamAbandonedException extends RuntimeException {
        StreamAbandonedException() {
            super("Luồng Gemini đã bị bỏ", null, false, false);
        }
    }

    /**
     * Gọi Gemini streamGenerateContent (SSE). Chữ được đẩy xuống client ngay khi nhận.
     * Watchdog: nếu chưa có chunk đầu tiên sau firstTokenTimeoutMs thì bỏ luồng và ném FirstTokenTimeoutException.
     */
    private void streamLlmCall(String targetModel, String requestJson, LlmStream llm, SseEmitter emitter,
                               Observation parent, int iteration) throws Exception {
        Observation observation = Observation.createNotStarted("ai.llm.call", observationRegistry)
                .parentObservation(parent)
                .contextualName("chat " + targetModel)
                .lowCardinalityKeyValue("gen_ai.system", "gemini")
                .lowCardinalityKeyValue("gen_ai.operation.name", "chat")
                .lowCardinalityKeyValue("gen_ai.request.model", targetModel)
                .lowCardinalityKeyValue("ai.iteration", String.valueOf(iteration))
                .start();
        long startNs = System.nanoTime();
        try {
            if (geminiStreamRestClient == null) {
                return;
            }
            String endpoint = "/models/" + targetModel + ":streamGenerateContent?alt=sse";
            CompletableFuture<Void> call = CompletableFuture.runAsync(
                    () -> doStream(endpoint, requestJson, llm, emitter), aiStreamingExecutor);

            long timeoutMs = routerProperties.getFirstTokenTimeoutMs();
            try {
                CompletableFuture.anyOf(llm.firstChunk, call).get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                llm.abandon();
                call.cancel(true);
                throw new FirstTokenTimeoutException("Watchdog timeout sau " + timeoutMs + "ms không nhận được chunk đầu tiên", te);
            } catch (ExecutionException ee) {
                llm.abandon();
                throw unwrap(ee);
            }

            if (meterRegistry != null && llm.firstChunk.isDone()) {
                meterRegistry.timer("ai.latency.ttft", "model", targetModel)
                        .record(System.nanoTime() - startNs, TimeUnit.NANOSECONDS);
            }

            try {
                call.get();
            } catch (ExecutionException ee) {
                llm.abandon();
                throw unwrap(ee);
            } catch (InterruptedException ie) {
                llm.abandon();
                Thread.currentThread().interrupt();
                throw ie;
            }

            observation.highCardinalityKeyValue("gen_ai.usage.total_tokens", String.valueOf(llm.totalTokens));
            observation.highCardinalityKeyValue("gen_ai.response.finish_reasons", String.valueOf(llm.finishReason));
            observation.highCardinalityKeyValue("ai.function_calls", String.valueOf(llm.functionCalls.size()));
            if (meterRegistry != null) {
                meterRegistry.timer("ai.latency.llm_call", "model", targetModel)
                        .record(System.nanoTime() - startNs, TimeUnit.NANOSECONDS);
            }
        } catch (Exception e) {
            observation.error(e);
            throw e;
        } finally {
            observation.stop();
        }
    }

    private void doStream(String endpoint, String requestJson, LlmStream llm, SseEmitter emitter) {
        geminiStreamRestClient.post()
                .uri(endpoint)
                .header("x-goog-api-key", apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(requestJson)
                .exchange((request, response) -> {
                    HttpStatusCode status = response.getStatusCode();
                    if (status.isError()) {
                        byte[] errorBody = response.getBody().readAllBytes();
                        String statusText = response.getStatusText();
                        if (status.is4xxClientError()) {
                            throw HttpClientErrorException.create(status, statusText, response.getHeaders(), errorBody, StandardCharsets.UTF_8);
                        }
                        throw HttpServerErrorException.create(status, statusText, response.getHeaders(), errorBody, StandardCharsets.UTF_8);
                    }
                    InputStream in = response.getBody();
                    llm.body = in;
                    try {
                        GeminiSseParser.parse(in, objectMapper, chunk -> onStreamChunk(chunk, llm, emitter));
                    } catch (IOException ioe) {
                        if (llm.abandoned.get()) {
                            throw new StreamAbandonedException();
                        }
                        throw ioe;
                    }
                    return null;
                }, true);
    }

    private void onStreamChunk(JsonNode chunk, LlmStream llm, SseEmitter emitter) {
        if (llm.abandoned.get()) {
            throw new StreamAbandonedException();
        }
        llm.firstChunk.complete(null);

        JsonNode promptFeedback = chunk.path("promptFeedback");
        if (promptFeedback.has("blockReason")) {
            llm.promptBlockReason = promptFeedback.path("blockReason").asText();
        }

        JsonNode usage = chunk.path("usageMetadata");
        if (usage.has("totalTokenCount")) {
            // Trong một luồng, usageMetadata là số cộng dồn: lấy giá trị mới nhất
            llm.totalTokens = usage.path("totalTokenCount").asInt();
        }

        JsonNode candidates = chunk.path("candidates");
        if (!candidates.isArray() || candidates.isEmpty()) {
            return;
        }
        JsonNode candidate = candidates.get(0);
        if (candidate.hasNonNull("finishReason")) {
            llm.finishReason = candidate.path("finishReason").asText();
        }

        JsonNode parts = candidate.path("content").path("parts");
        if (!parts.isArray()) {
            return;
        }
        for (JsonNode part : parts) {
            llm.modelParts.add(objectMapper.convertValue(part, MAP_TYPE));
            if (part.has("functionCall")) {
                llm.functionCalls.add(part.get("functionCall"));
            } else if (part.has("text") && !part.path("thought").asBoolean(false)) {
                String delta = part.get("text").asText("");
                if (delta.isEmpty()) {
                    continue;
                }
                if (llm.prefixSeparator && llm.text.isEmpty()) {
                    delta = "\n\n" + delta;
                }
                llm.text.append(delta);
                sendTextDelta(emitter, delta);
                llm.emittedText = true;
            }
        }
    }

    /**
     * Ghi metric các tín hiệu chặn an toàn. Trả về true nếu lượt bị Gemini chặn.
     */
    private boolean recordSafetySignals(LlmStream llm) {
        boolean blocked = false;
        if (llm.promptBlockReason != null) {
            blocked = true;
            SafetyBlockCategory.fromPromptBlockReason(llm.promptBlockReason).ifPresent(category -> {
                if (meterRegistry != null) {
                    meterRegistry.counter("ai.gemini.safety.blocks", "category", category.name()).increment();
                }
            });
        }
        Optional<SafetyBlockCategory> finishCategory = SafetyBlockCategory.fromCandidateFinishReason(llm.finishReason);
        if (finishCategory.isPresent()) {
            blocked = true;
            if (meterRegistry != null) {
                meterRegistry.counter("ai.gemini.safety.blocks", "category", finishCategory.get().name()).increment();
            }
        }
        return blocked;
    }

    private void countClientErrors(Exception callEx) {
        if (meterRegistry == null) {
            return;
        }
        Throwable t = callEx;
        while (t != null) {
            if (t instanceof HttpClientErrorException http) {
                int code = http.getStatusCode().value();
                if (code == 400 || code == 403) {
                    meterRegistry.counter("ai.gemini.client.errors", "status", String.valueOf(code)).increment();
                }
                return;
            }
            t = t.getCause();
        }
    }

    private String canonicalJson(Map<String, Object> args) {
        try {
            return objectMapper.writeValueAsString(new TreeMap<>(args != null ? args : Map.of()));
        } catch (Exception e) {
            return String.valueOf(args);
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= MAX_TRACE_ATTRIBUTE_CHARS ? value : value.substring(0, MAX_TRACE_ATTRIBUTE_CHARS) + "…";
    }

    private static Exception unwrap(ExecutionException ee) {
        Throwable cause = ee.getCause();
        if (cause instanceof CompletionException ce && ce.getCause() != null) {
            cause = ce.getCause();
        }
        if (cause instanceof Exception ex) {
            return ex;
        }
        return new RuntimeException(cause);
    }

    private static boolean hasCause(Throwable t, Class<? extends Throwable> type) {
        while (t != null) {
            if (type.isInstance(t)) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private boolean isClientAbort(Throwable t) {
        while (t != null) {
            if (t instanceof ClientDisconnectedException) {
                return true;
            }
            String className = t.getClass().getName();
            if (className.contains("ClientAbortException") || className.contains("AsyncRequestNotUsableException")) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private void sendToolStatusEvent(SseEmitter emitter, String toolName) {
        try {
            String message = getToolStatusDescription(toolName);
            Map<String, Object> statusPacket = Map.of(
                    "type", "tool_status",
                    "toolName", toolName,
                    "message", message
            );
            emitter.send(SseEmitter.event().data(objectMapper.writeValueAsString(statusPacket)));
        } catch (Exception e) {
            log.debug("[Agent Orchestrator] Không thể gửi tool_status: {}", e.getMessage());
        }
    }

    private String getToolStatusDescription(String toolName) {
        return switch (toolName) {
            case GeminiToolDeclarationFactory.TOOL_SEARCH_MUSIC_LIBRARY -> "Đang tìm kiếm bài hát trong kho nhạc...";
            case GeminiToolDeclarationFactory.TOOL_GET_TOP_TRENDING -> "Đang xem bảng xếp hạng thịnh hành...";
            case GeminiToolDeclarationFactory.TOOL_GET_USER_RECOMMENDATIONS -> "Đang phân tích gu âm nhạc của bạn...";
            case GeminiToolDeclarationFactory.TOOL_TRIGGER_PLAYER_ACTION -> "Đang chuẩn bị phát nhạc...";
            case GeminiToolDeclarationFactory.TOOL_PROPOSE_AI_PLAYLIST -> "Đang tạo danh sách phát đề xuất...";
            default -> "Đang xử lý dữ liệu âm nhạc...";
        };
    }

    /**
     * Đẩy một đoạn chữ xuống client. Nếu client đã đóng kết nối thì ném ClientDisconnectedException
     * để dừng đọc Gemini ngay (không tốn thêm token).
     */
    private void sendTextDelta(SseEmitter emitter, String delta) {
        try {
            Map<String, Object> chunkPacket = Map.of(
                    "delta", delta,
                    "done", false
            );
            emitter.send(SseEmitter.event().data(objectMapper.writeValueAsString(chunkPacket)));
        } catch (IOException | IllegalStateException e) {
            throw new ClientDisconnectedException(e);
        }
    }

    private void sendErrorPacket(SseEmitter emitter, String errorCode) {
        try {
            Map<String, Object> errorPacket = Map.of(
                    "delta", "",
                    "done", true,
                    "status", "ERROR",
                    "errorCode", errorCode
            );
            emitter.send(SseEmitter.event().data(objectMapper.writeValueAsString(errorPacket)));
            emitter.complete();
        } catch (Exception ignored) {}
    }
}
