package com.devteria.identityservice.service;

import com.devteria.identityservice.configuration.AiRouterProperties;
import com.devteria.identityservice.dto.response.SongCardDto;
import com.devteria.identityservice.enums.AgentStopReason;
import com.devteria.identityservice.enums.AiPersona;
import com.devteria.identityservice.enums.MessageStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Kiểm thử vòng lặp Agent sau khi chuyển sang streamGenerateContent:
 * streaming thật, cộng dồn token, stop reason, chặn gọi tool lặp, tracing.
 */
class AiAgentOrchestratorStreamingTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Deque<List<String>> scriptedCalls = new ConcurrentLinkedDeque<>();
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();
    private final List<String> observationNames = new CopyOnWriteArrayList<>();
    private final Map<String, String> parentOf = new ConcurrentHashMap<>();
    private final AtomicInteger searchCalls = new AtomicInteger();

    private ExecutorService executor;
    private SimpleMeterRegistry meterRegistry;
    private AiAgentOrchestrator orchestrator;

    /** SseEmitter ghi lại mọi gói dữ liệu đã gửi. */
    static class RecordingEmitter extends SseEmitter {
        final List<String> packets = new CopyOnWriteArrayList<>();

        RecordingEmitter() {
            super(10_000L);
        }

        @Override
        public void send(SseEventBuilder builder) {
            builder.build().forEach(part -> {
                if (part.getData() instanceof String s && s.startsWith("{")) {
                    packets.add(s);
                }
            });
        }
    }

    private class CountingRetrievalService extends MusicRetrievalService {
        CountingRetrievalService() {
            super(null, null, null, null);
        }

        @Override
        public List<SongCardDto> searchSongs(String query, String genre, String artist, int limit) {
            searchCalls.incrementAndGet();
            return List.of(SongCardDto.builder().id("s-1").name("Nơi Này Có Anh").artistNames("Sơn Tùng M-TP").build());
        }

        @Override
        public List<SongCardDto> getTopTrendingSongs(int limit) {
            return List.of(SongCardDto.builder().id("t-1").name("Trending").artistNames("A").build());
        }

        @Override
        public String formatSongsAsGroundingXml(List<SongCardDto> songs) {
            return "<retrieved_music_library count=\"" + songs.size() + "\"></retrieved_music_library>";
        }
    }

    @BeforeEach
    void setUp() {
        executor = Executors.newCachedThreadPool();
        meterRegistry = new SimpleMeterRegistry();

        RestClient restClient = mock(RestClient.class);
        RestClient.RequestBodyUriSpec uriSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        when(restClient.post()).thenReturn(uriSpec);
        when(uriSpec.uri(anyString())).thenReturn(bodySpec);
        when(bodySpec.header(anyString(), anyString())).thenReturn(bodySpec);
        when(bodySpec.contentType(any())).thenReturn(bodySpec);
        when(bodySpec.body(anyString())).thenAnswer(inv -> {
            requestBodies.add(inv.getArgument(0));
            return bodySpec;
        });
        when(bodySpec.exchange(any(), anyBoolean())).thenAnswer(inv -> {
            RestClient.RequestHeadersSpec.ExchangeFunction<?> fn = inv.getArgument(0);
            List<String> chunks = scriptedCalls.pollFirst();
            if (chunks == null) {
                throw new IllegalStateException("Không còn phản hồi kịch bản cho lần gọi Gemini này");
            }
            return fn.exchange(mock(HttpRequest.class), GeminiStreamTestSupport.sseResponse(chunks));
        });

        AiRouterProperties properties = new AiRouterProperties();
        properties.setFastTierModel("gemini-3.5-flash-lite");
        properties.setReasoningTierModel("gemini-2.5-pro");
        properties.setFirstTokenTimeoutMs(2000);
        CircuitBreakerRegistry breakerRegistry = CircuitBreakerRegistry.ofDefaults();

        ObservationRegistry observationRegistry = ObservationRegistry.create();
        observationRegistry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public void onStart(Observation.Context context) {
                observationNames.add(context.getName());
                if (context.getParentObservation() != null) {
                    parentOf.put(context.getName(), context.getParentObservation().getContextView().getName());
                }
            }

            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }
        });

        orchestrator = new AiAgentOrchestrator(
                restClient, restClient, objectMapper,
                new GeminiToolDeclarationFactory(),
                new MusicToolExecutor(new CountingRetrievalService()),
                executor, new Semaphore(10),
                new ModelRouterService(properties, breakerRegistry, meterRegistry),
                properties, breakerRegistry, meterRegistry,
                new CanCacheEvaluator(), new TelemetryService(meterRegistry),
                observationRegistry);
        ReflectionTestUtils.setField(orchestrator, "apiKey", "test-api-key");
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    // ---------- Kịch bản phản hồi Gemini ----------

    private static String textChunk(String text, Integer totalTokens) {
        String usage = totalTokens != null ? ",\"usageMetadata\":{\"totalTokenCount\":" + totalTokens + "}" : "";
        return "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"" + text + "\"}]}}]" + usage + "}";
    }

    private static String toolCallChunk(String tool, String argsJson, int totalTokens) {
        return "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"functionCall\":{\"name\":\"" + tool
                + "\",\"args\":" + argsJson + "},\"thoughtSignature\":\"sig-abc\"}]}}],"
                + "\"usageMetadata\":{\"totalTokenCount\":" + totalTokens + "}}";
    }

    private AiAgentOrchestrator.AgentTurnResult runTurn(RecordingEmitter emitter) throws InterruptedException {
        return runTurn(emitter, "Tìm cho mình nhạc Sơn Tùng");
    }

    private AiAgentOrchestrator.AgentTurnResult runTurn(RecordingEmitter emitter, String prompt) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<AiAgentOrchestrator.AgentTurnResult> result = new AtomicReference<>();
        orchestrator.orchestrateTurn("testuser", prompt,
                List.of(Map.of("role", "user", "parts", List.of(Map.of("text", prompt)))),
                "System prompt", AiPersona.GENZ_DJ, null, false, emitter,
                r -> {
                    result.set(r);
                    latch.countDown();
                });
        assertTrue(latch.await(5, TimeUnit.SECONDS), "Lượt Agent phải kết thúc");
        return result.get();
    }

    private List<String> deltas(RecordingEmitter emitter) throws Exception {
        List<String> out = new ArrayList<>();
        for (String packet : emitter.packets) {
            JsonNode node = objectMapper.readTree(packet);
            if (!node.path("done").asBoolean(true) && node.has("delta")) {
                out.add(node.get("delta").asText());
            }
        }
        return out;
    }

    private JsonNode lastPacket(RecordingEmitter emitter) throws Exception {
        return objectMapper.readTree(emitter.packets.get(emitter.packets.size() - 1));
    }

    // ---------- Test ----------

    @Test
    @DisplayName("Streaming thật: mỗi chunk Gemini được đẩy xuống client thành một delta riêng, theo đúng thứ tự")
    void streamsEachGeminiChunkAsDelta() throws Exception {
        scriptedCalls.add(List.of(textChunk("Chào bạn, ", null), textChunk("đây là ", null), textChunk("nhạc chill!", 42)));
        RecordingEmitter emitter = new RecordingEmitter();

        AiAgentOrchestrator.AgentTurnResult result = runTurn(emitter);

        assertEquals(List.of("Chào bạn, ", "đây là ", "nhạc chill!"), deltas(emitter));
        assertEquals(MessageStatus.COMPLETE, result.status());
        assertEquals("Chào bạn, đây là nhạc chill!", result.fullText());
        assertEquals(AgentStopReason.FINAL_ANSWER, result.stopReason());
        assertTrue(requestBodies.get(0).contains("\"tools\""), "Vòng đầu phải gửi kèm tools");
        JsonNode complete = lastPacket(emitter);
        assertTrue(complete.path("done").asBoolean());
        assertEquals("FINAL_ANSWER", complete.path("stopReason").asText());
    }

    @Test
    @DisplayName("Token được cộng dồn qua mọi vòng lặp (trước đây chỉ giữ token của vòng cuối)")
    void sumsTokensAcrossIterations() throws Exception {
        scriptedCalls.add(List.of(toolCallChunk("search_music_library", "{\"query\":\"Sơn Tùng\"}", 120)));
        scriptedCalls.add(List.of(textChunk("Có bài Nơi Này Có Anh nè!", 200)));
        RecordingEmitter emitter = new RecordingEmitter();

        AiAgentOrchestrator.AgentTurnResult result = runTurn(emitter);

        assertEquals(320, result.totalTokens());
        assertEquals(320, lastPacket(emitter).path("totalTokens").asInt());
        assertEquals(1, result.suggestedSongs().size());
        // Lượt model gửi lại cho Gemini phải giữ nguyên thoughtSignature của functionCall
        assertTrue(requestBodies.get(1).contains("sig-abc"));
    }

    @Test
    @DisplayName("Gọi lặp cùng tool + cùng tham số: không chạy tool lần 2, buộc trả lời, stopReason = REPEATED_TOOL_CALL")
    void blocksRepeatedIdenticalToolCall() throws Exception {
        scriptedCalls.add(List.of(toolCallChunk("search_music_library", "{\"query\":\"Sơn Tùng\",\"limit\":5}", 10)));
        // Cùng tham số nhưng khác thứ tự key: vẫn phải bị coi là lặp
        scriptedCalls.add(List.of(toolCallChunk("search_music_library", "{\"limit\":5,\"query\":\"Sơn Tùng\"}", 10)));
        scriptedCalls.add(List.of(textChunk("Mình gợi ý Nơi Này Có Anh nhé.", 10)));
        RecordingEmitter emitter = new RecordingEmitter();

        AiAgentOrchestrator.AgentTurnResult result = runTurn(emitter);

        assertEquals(1, searchCalls.get(), "Tool chỉ được thực thi một lần");
        assertEquals(AgentStopReason.REPEATED_TOOL_CALL, result.stopReason());
        assertEquals(MessageStatus.COMPLETE, result.status());
        assertFalse(requestBodies.get(2).contains("\"tools\""), "Sau khi phát hiện lặp, vòng tiếp theo không được gửi tools");
        assertEquals(1.0, meterRegistry.counter("ai.agent.repeated_tool_calls", "tool", "search_music_library").count());
    }

    @Test
    @DisplayName("Chạm MAX_TOOL_ITERATIONS: vòng cuối không gửi tools, stopReason = MAX_ITERATIONS")
    void stopsAtMaxIterations() throws Exception {
        scriptedCalls.add(List.of(toolCallChunk("search_music_library", "{\"query\":\"A\"}", 10)));
        scriptedCalls.add(List.of(toolCallChunk("get_top_trending_songs", "{\"limit\":3}", 10)));
        scriptedCalls.add(List.of(textChunk("Đây là tổng hợp của mình.", 10)));
        RecordingEmitter emitter = new RecordingEmitter();

        AiAgentOrchestrator.AgentTurnResult result = runTurn(emitter);

        assertEquals(3, requestBodies.size());
        assertFalse(requestBodies.get(2).contains("\"tools\""));
        assertEquals(AgentStopReason.MAX_ITERATIONS, result.stopReason());
        assertEquals(1.0, meterRegistry.counter("ai.agent.stop", "reason", "MAX_ITERATIONS").count());
    }

    @Test
    @DisplayName("Gemini trả về rỗng: báo lỗi AI_EMPTY_RESPONSE thay vì COMPLETE với nội dung trống")
    void emptyResponseIsReportedAsError() throws Exception {
        scriptedCalls.add(List.of("{\"candidates\":[]}"));
        RecordingEmitter emitter = new RecordingEmitter();

        AiAgentOrchestrator.AgentTurnResult result = runTurn(emitter);

        assertEquals(MessageStatus.FAILED, result.status());
        assertEquals(AgentStopReason.EMPTY_RESPONSE, result.stopReason());
        JsonNode last = lastPacket(emitter);
        assertEquals("ERROR", last.path("status").asText());
        assertEquals("AI_EMPTY_RESPONSE", last.path("errorCode").asText());
    }

    @Test
    @DisplayName("Gemini chặn vì an toàn: báo lỗi AI_SAFETY_BLOCKED, stopReason = SAFETY_BLOCKED")
    void safetyBlockIsReported() throws Exception {
        scriptedCalls.add(List.of("{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}"));
        RecordingEmitter emitter = new RecordingEmitter();

        AiAgentOrchestrator.AgentTurnResult result = runTurn(emitter);

        assertEquals(AgentStopReason.SAFETY_BLOCKED, result.stopReason());
        assertEquals("AI_SAFETY_BLOCKED", lastPacket(emitter).path("errorCode").asText());
        assertEquals(1.0, meterRegistry.counter("ai.gemini.safety.blocks", "category", "SAFETY").count());
    }

    @Test
    @DisplayName("Có bài hát nhưng model không viết chữ: thêm câu mặc định, vẫn COMPLETE")
    void addsDefaultTextWhenOnlySongsReturned() throws Exception {
        scriptedCalls.add(List.of(toolCallChunk("search_music_library", "{\"query\":\"A\"}", 10)));
        scriptedCalls.add(List.of("{\"candidates\":[{\"content\":{\"parts\":[]},\"finishReason\":\"STOP\"}]}"));
        RecordingEmitter emitter = new RecordingEmitter();

        AiAgentOrchestrator.AgentTurnResult result = runTurn(emitter);

        assertEquals(MessageStatus.COMPLETE, result.status());
        assertEquals(AiAgentOrchestrator.EMPTY_TEXT_WITH_RESULTS, result.fullText());
        assertEquals(1, result.suggestedSongs().size());
    }

    @Test
    @DisplayName("Tracing: mỗi lượt có span ai.agent.turn, bên trong là ai.llm.call và ai.tool.call")
    void createsTraceHierarchy() throws Exception {
        scriptedCalls.add(List.of(toolCallChunk("search_music_library", "{\"query\":\"A\"}", 10)));
        scriptedCalls.add(List.of(textChunk("Xong!", 10)));

        runTurn(new RecordingEmitter());

        assertEquals(1, Collections.frequency(observationNames, "ai.agent.turn"));
        assertEquals(2, Collections.frequency(observationNames, "ai.llm.call"));
        assertEquals(1, Collections.frequency(observationNames, "ai.tool.call"));
        assertEquals("ai.agent.turn", parentOf.get("ai.llm.call"));
        assertEquals("ai.agent.turn", parentOf.get("ai.tool.call"));
    }

    @Test
    @DisplayName("Người dùng nói rõ 'lưu thành playlist' -> đề xuất playlist được đánh dấu autoSave")
    void marksPlaylistProposalAutoSaveWhenUserExplicitlyAsks() throws Exception {
        scriptedCalls.add(List.of(toolCallChunk("search_music_library", "{\"query\":\"lofi\"}", 50)));
        scriptedCalls.add(List.of(toolCallChunk("propose_ai_playlist",
                "{\"playlist_title\":\"Học bài\",\"song_ids\":[\"s-1\",\"bịa-id\"]}", 50)));
        scriptedCalls.add(List.of(textChunk("Đã gom playlist Học bài cho bạn!", 50)));

        AiAgentOrchestrator.AgentTurnResult result = runTurn(new RecordingEmitter(), "Mở 5 bài lofi rồi lưu thành playlist học bài");

        assertNotNull(result.playlistProposal());
        assertTrue(result.playlistProposal().isAutoSave());
        // ID bịa vẫn bị lọc bỏ như trước
        assertEquals(List.of("s-1"), result.playlistProposal().getSongs().stream().map(SongCardDto::getId).toList());
    }

    @Test
    @DisplayName("Chỉ nhờ gợi ý playlist -> vẫn cần người dùng xác nhận (autoSave=false)")
    void keepsConfirmationWhenUserOnlyAsksForSuggestion() throws Exception {
        scriptedCalls.add(List.of(toolCallChunk("search_music_library", "{\"query\":\"lofi\"}", 50)));
        scriptedCalls.add(List.of(toolCallChunk("propose_ai_playlist",
                "{\"playlist_title\":\"Lofi\",\"song_ids\":[\"s-1\"]}", 50)));
        scriptedCalls.add(List.of(textChunk("Playlist lofi đây nè!", 50)));

        AiAgentOrchestrator.AgentTurnResult result = runTurn(new RecordingEmitter(), "Gợi ý cho mình một playlist lofi để xem trước");

        assertNotNull(result.playlistProposal());
        assertFalse(result.playlistProposal().isAutoSave());
    }
}
