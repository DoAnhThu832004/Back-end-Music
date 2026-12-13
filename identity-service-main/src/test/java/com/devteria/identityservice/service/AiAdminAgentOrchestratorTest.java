package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.response.AdminActionCardDto;
import com.devteria.identityservice.dto.response.AdminAiChatResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AiAdminAgentOrchestratorTest {

    @Mock
    private RestClient geminiRestClient;

    @Mock
    private RestClient.RequestBodyUriSpec requestBodyUriSpec;

    @Mock
    private RestClient.RequestBodySpec requestBodySpec;

    @Mock
    private RestClient.ResponseSpec responseSpec;

    @Mock
    private AdminToolDeclarationFactory toolDeclarationFactory;

    @Mock
    private AdminToolExecutor adminToolExecutor;

    private ObjectMapper objectMapper;
    private AiAdminAgentOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        orchestrator = new AiAdminAgentOrchestrator(
                geminiRestClient,
                objectMapper,
                toolDeclarationFactory,
                adminToolExecutor
        );
        ReflectionTestUtils.setField(orchestrator, "apiKey", "test-api-key");
        ReflectionTestUtils.setField(orchestrator, "model", "gemini-1.5-flash");
    }

    private void mockGeminiRestClient(String... responses) {
        when(geminiRestClient.post()).thenReturn(requestBodyUriSpec);
        when(requestBodyUriSpec.uri(anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.header(anyString(), anyString())).thenReturn(requestBodySpec);
        when(requestBodySpec.body(any(String.class))).thenReturn(requestBodySpec);
        when(requestBodySpec.retrieve()).thenReturn(responseSpec);

        if (responses.length == 1) {
            when(responseSpec.body(String.class)).thenReturn(responses[0]);
        } else if (responses.length > 1) {
            when(responseSpec.body(String.class)).thenReturn(responses[0], java.util.Arrays.copyOfRange(responses, 1, responses.length));
        }
    }

    @Test
    @DisplayName("B6 (Graceful Fallback): Khi Gemini phản hồi rỗng, trả về câu thông báo thân thiện")
    void chatWithAdmin_GracefulFallback_WhenGeminiReturnsEmpty() {
        when(toolDeclarationFactory.buildToolDeclarations()).thenReturn(List.of());
        mockGeminiRestClient("");

        AdminAiChatResponse response = orchestrator.processAdminMessage("Lệnh kiểm toán", "admin_minh");

        assertThat(response).isNotNull();
        assertThat(response.getMessage()).contains("Hệ thống AI hiện đang bận hoặc không thể phân tích yêu cầu");
    }

    @Test
    @DisplayName("B5 (Giao thức Gemini): Khi Gemini trả về >= 2 function calls trong 1 lượt, chỉ thực thi lệnh đầu và trả functionResponse lỗi cho các lệnh còn lại")
    void chatWithAdmin_MultipleFunctionCalls_ExecutesFirstAndReturnsErrorResponseForRest() {
        when(toolDeclarationFactory.buildToolDeclarations()).thenReturn(List.of());

        // Lượt 1: Gemini trả về 2 function calls trong cùng 1 turn
        String geminiTurn1 = """
        {
          "candidates": [
            {
              "content": {
                "role": "model",
                "parts": [
                  {
                    "functionCall": {
                      "name": "admin_preview_update_song",
                      "args": { "songIdentifier": "Nơi Này Có Anh", "name": "Nơi Này Có Em" }
                    }
                  },
                  {
                    "functionCall": {
                      "name": "admin_request_delete_song",
                      "args": { "songIdentifier": "Lạc Trôi", "reason": "Test" }
                    }
                  }
                ]
              }
            }
          ]
        }
        """;

        // Lượt 2: Gemini trả về câu trả lời văn bản cuối cùng
        String geminiTurn2 = """
        {
          "candidates": [
            {
              "content": {
                "role": "model",
                "parts": [
                  { "text": "Đã tạo đề xuất cập nhật bài hát Nơi Này Có Anh." }
                ]
              }
            }
          ]
        }
        """;

        mockGeminiRestClient(geminiTurn1, geminiTurn2);

        AdminActionCardDto card = AdminActionCardDto.builder()
                .proposalId("prop-1")
                .actionType("UPDATE_SONG")
                .summary("Cập nhật bài hát 'Nơi Này Có Anh'")
                .build();

        when(adminToolExecutor.execute(eq("admin_preview_update_song"), anyMap(), eq("admin_minh")))
                .thenReturn(new AdminToolExecutor.ToolExecutionOutput("Tạo đề xuất thành công", card, null, null));

        AdminAiChatResponse response = orchestrator.processAdminMessage("Sửa bài Nơi Này Có Anh và xóa bài Lạc Trôi", "admin_minh");

        assertThat(response).isNotNull();
        assertThat(response.getMessage()).contains("Đã tạo đề xuất cập nhật");
        assertThat(response.getActionCard()).isNotNull();
        assertThat(response.getActionCard().getProposalId()).isEqualTo("prop-1");

        // Xác minh chỉ có tool đầu tiên được thực thi
        verify(adminToolExecutor, times(1)).execute(eq("admin_preview_update_song"), anyMap(), eq("admin_minh"));
        verify(adminToolExecutor, never()).execute(eq("admin_request_delete_song"), anyMap(), anyString());

        // Bắt request ở lượt 2 để xác minh functionResponse thứ 2 chứa error block
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestBodySpec, times(2)).body(bodyCaptor.capture());

        String secondTurnPayload = bodyCaptor.getAllValues().get(1);
        assertThat(secondTurnPayload).contains("Mỗi lượt chỉ được tạo tối đa 1 đề xuất quản trị");
        assertThat(secondTurnPayload).contains("admin_request_delete_song");
    }
}
