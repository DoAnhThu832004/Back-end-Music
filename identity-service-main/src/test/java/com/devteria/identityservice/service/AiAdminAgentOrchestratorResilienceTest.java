package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.response.AdminAiChatResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * AI Admin Co-pilot: ẩn lỗi nội bộ, circuit breaker, nhớ ngữ cảnh theo cuộc trò chuyện.
 */
class AiAdminAgentOrchestratorResilienceTest {

    private RestClient restClient;
    private RestClient.ResponseSpec responseSpec;
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();
    private CircuitBreakerRegistry breakerRegistry;
    private AiAdminAgentOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        restClient = mock(RestClient.class);
        RestClient.RequestBodyUriSpec uriSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        responseSpec = mock(RestClient.ResponseSpec.class);
        when(restClient.post()).thenReturn(uriSpec);
        when(uriSpec.uri(anyString())).thenReturn(bodySpec);
        when(bodySpec.header(anyString(), anyString())).thenReturn(bodySpec);
        when(bodySpec.body(anyString())).thenAnswer(inv -> {
            requestBodies.add(inv.getArgument(0));
            return bodySpec;
        });
        when(bodySpec.retrieve()).thenReturn(responseSpec);

        AdminToolDeclarationFactory toolFactory = mock(AdminToolDeclarationFactory.class);
        when(toolFactory.buildToolDeclarations()).thenReturn(List.of());

        breakerRegistry = CircuitBreakerRegistry.ofDefaults();
        orchestrator = new AiAdminAgentOrchestrator(restClient, new ObjectMapper(), toolFactory,
                mock(AdminToolExecutor.class), new AdminConversationMemory(), breakerRegistry);
        ReflectionTestUtils.setField(orchestrator, "apiKey", "test-api-key");
        ReflectionTestUtils.setField(orchestrator, "model", "gemini-test");
    }

    private static String text(String reply) {
        return "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" + reply + "\"}]}}]}";
    }

    @Test
    @DisplayName("Lỗi gọi Gemini: không trả ex.getMessage() (URL, key...) về giao diện")
    void doesNotLeakInternalErrorDetails() {
        when(responseSpec.body(String.class)).thenThrow(
                new ResourceAccessException("I/O error on POST https://internal-host/v1beta?key=SECRET-KEY"));

        AdminAiChatResponse response = orchestrator.processAdminMessage("Kiểm toán kho nhạc", "admin_minh");

        assertThat(response.getMessage()).isEqualTo(AiAdminAgentOrchestrator.MSG_AI_UNAVAILABLE);
        assertThat(response.getMessage()).doesNotContain("SECRET-KEY").doesNotContain("internal-host");
    }

    @Test
    @DisplayName("Circuit breaker mở: trả lời ngay, không gọi Gemini")
    void breakerOpenShortCircuits() {
        breakerRegistry.circuitBreaker(AiAdminAgentOrchestrator.CIRCUIT_BREAKER_INSTANCE).transitionToOpenState();

        AdminAiChatResponse response = orchestrator.processAdminMessage("Kiểm toán kho nhạc", "admin_minh");

        assertThat(response.getMessage()).isEqualTo(AiAdminAgentOrchestrator.MSG_AI_BREAKER_OPEN);
        verify(restClient, never()).post();
    }

    @Test
    @DisplayName("Nhớ ngữ cảnh: lượt 2 của cùng cuộc trò chuyện gửi kèm lượt 1; cuộc trò chuyện khác thì không")
    void remembersPreviousTurnsPerConversation() {
        when(responseSpec.body(String.class)).thenReturn(
                text("Tìm thấy bài Lạc Trôi của Sơn Tùng M-TP."),
                text("Đã ghi nhận."),
                text("Chào admin."));

        orchestrator.processAdminMessage("Tìm bài Lạc Trôi", "admin_minh", "conv-1");
        orchestrator.processAdminMessage("Đổi thể loại bài vừa rồi thành Ballad", "admin_minh", "conv-1");
        orchestrator.processAdminMessage("Xin chào", "admin_minh", "conv-2");

        assertThat(requestBodies.get(1))
                .contains("Tìm bài Lạc Trôi")
                .contains("Tìm thấy bài Lạc Trôi của Sơn Tùng M-TP.")
                .contains("Đổi thể loại bài vừa rồi thành Ballad");
        assertThat(requestBodies.get(2)).doesNotContain("Lạc Trôi");
    }

    @Test
    @DisplayName("Ngữ cảnh tách theo admin và xóa được khi bắt đầu cuộc trò chuyện mới")
    void conversationIsScopedPerAdminAndClearable() {
        when(responseSpec.body(String.class)).thenReturn(text("Tìm thấy bài Lạc Trôi."), text("OK"), text("OK"));

        orchestrator.processAdminMessage("Tìm bài Lạc Trôi", "admin_minh", "conv-1");
        orchestrator.processAdminMessage("Tiếp tục", "admin_khac", "conv-1");
        orchestrator.clearConversation("admin_minh", "conv-1");
        orchestrator.processAdminMessage("Tiếp tục", "admin_minh", "conv-1");

        assertThat(requestBodies.get(1)).doesNotContain("Lạc Trôi");
        assertThat(requestBodies.get(2)).doesNotContain("Lạc Trôi");
    }

    @Test
    @DisplayName("Bộ nhớ giới hạn số tin nhắn, bỏ cặp cũ nhất trước")
    void memoryIsBounded() {
        AdminConversationMemory memory = new AdminConversationMemory();
        for (int i = 0; i < 20; i++) {
            memory.append("admin", "c", "hỏi " + i, "đáp " + i);
        }
        var history = memory.history("admin", "c");
        assertThat(history).hasSize(AdminConversationMemory.MAX_MESSAGES);
        assertThat(history.get(0).get("role")).isEqualTo("user");
        assertThat(history.get(history.size() - 1).toString()).contains("đáp 19");
    }
}
