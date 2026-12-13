package com.devteria.identityservice.controller;

import com.devteria.identityservice.dto.request.AdminAiChatRequest;
import com.devteria.identityservice.dto.request.DisambiguateSelectRequest;
import com.devteria.identityservice.dto.request.PatchProposalRequest;
import com.devteria.identityservice.dto.response.AdminActionCardDto;
import com.devteria.identityservice.dto.response.AdminAiChatResponse;
import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.service.AdminActionProposalService;
import com.devteria.identityservice.service.AiAdminAgentOrchestrator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class AiAdminControllerTest {

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Mock
    private AiAdminAgentOrchestrator aiAdminAgentOrchestrator;

    @Mock
    private AdminActionProposalService proposalService;

    @Mock
    private com.devteria.identityservice.service.CatalogStewardService catalogStewardService;

    @InjectMocks
    private AiAdminController aiAdminController;

    private Authentication adminAuth;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(aiAdminController).build();
        adminAuth = new UsernamePasswordAuthenticationToken(
                "admin_minh",
                "password",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
        );
    }

    @Test
    @DisplayName("POST /api/admin/ai/chat - Admin gửi lệnh thành công")
    void testChatEndpoint_Success() throws Exception {
        AdminAiChatResponse mockResponse = AdminAiChatResponse.builder()
                .message("Đã tìm kiếm bài hát")
                .build();

        when(aiAdminAgentOrchestrator.processAdminMessage(eq("tìm bài Sơn Tùng"), eq("admin_minh"), eq("conv-1")))
                .thenReturn(mockResponse);

        AdminAiChatRequest request = new AdminAiChatRequest("tìm bài Sơn Tùng", "conv-1");

        mockMvc.perform(post("/api/admin/ai/chat")
                        .principal(adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.message").value("Đã tìm kiếm bài hát"));
    }

    @Test
    @DisplayName("DELETE /api/admin/ai/chat/conversations/{id} - Xóa ngữ cảnh cuộc trò chuyện của đúng admin")
    void testClearConversation_Success() throws Exception {
        mockMvc.perform(delete("/api/admin/ai/chat/conversations/conv-1")
                        .principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result").value("conv-1"));

        verify(aiAdminAgentOrchestrator).clearConversation("admin_minh", "conv-1");
    }

    @Test
    @DisplayName("PATCH /api/admin/ai/proposals/{id} - Chỉnh sửa bản nháp đề xuất thành công")
    void testPatchProposal_Success() throws Exception {
        AdminActionCardDto mockCard = AdminActionCardDto.builder()
                .proposalId("prop-1")
                .songName("Tên bài hát mới")
                .build();

        when(proposalService.patchPendingProposal(eq("prop-1"), any(PatchProposalRequest.class), eq("admin_minh")))
                .thenReturn(mockCard);

        PatchProposalRequest patchRequest = PatchProposalRequest.builder()
                .name("Tên bài hát mới")
                .description("Mô tả mới")
                .build();

        mockMvc.perform(patch("/api/admin/ai/proposals/prop-1")
                        .principal(adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(patchRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.proposalId").value("prop-1"))
                .andExpect(jsonPath("$.result.songName").value("Tên bài hát mới"));
    }

    @Test
    @DisplayName("POST /api/admin/ai/proposals/{id}/cancel - Hủy proposal thành công")
    void testCancelProposal_Success() throws Exception {
        doNothing().when(proposalService).cancelProposal(eq("prop-1"), eq("admin_minh"));

        mockMvc.perform(post("/api/admin/ai/proposals/prop-1/cancel")
                        .principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.message").value("Đã hủy bỏ đề xuất thành công"));
    }

    @Test
    @DisplayName("POST /api/admin/ai/disambiguate - Chọn bài hát thành công")
    void testDisambiguate_Success() throws Exception {
        AdminActionCardDto mockCard = AdminActionCardDto.builder()
                .proposalId("prop-chosen")
                .actionType("DELETE_SONG")
                .build();

        when(proposalService.createProposalFromSelectedSong(any(DisambiguateSelectRequest.class), eq("admin_minh")))
                .thenReturn(mockCard);

        DisambiguateSelectRequest request = DisambiguateSelectRequest.builder()
                .selectedSongId("song-uuid-1")
                .intentAction(ActionType.DELETE_SONG)
                .reason("Bản quyền")
                .build();

        mockMvc.perform(post("/api/admin/ai/disambiguate")
                        .principal(adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.proposalId").value("prop-chosen"));
    }

    @Test
    @DisplayName("POST /api/admin/ai/execute-action - Cổng thực thi duy nhất thành công")
    void testExecuteAction_Success() throws Exception {
        when(proposalService.executeProposal(eq("prop-1"), any(), any(), eq("admin_minh")))
                .thenReturn("Thành công");

        MockMultipartFile audioFile = new MockMultipartFile("audio", "test.mp3", "audio/mpeg", new byte[]{1, 2, 3});
        MockMultipartFile imageFile = new MockMultipartFile("image", "test.jpg", "image/jpeg", new byte[]{1, 2, 3});

        mockMvc.perform(multipart("/api/admin/ai/execute-action")
                        .file(audioFile)
                        .file(imageFile)
                        .param("proposalId", "prop-1")
                        .principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result").value("Thành công"));
    }

    @Test
    @DisplayName("POST /api/admin/ai/catalog-cleanup - chạy Catalog Steward cho đúng admin")
    void testCatalogCleanupEndpoint() throws Exception {
        when(catalogStewardService.scan("admin_minh", 5)).thenReturn(AdminActionCardDto.builder()
                .actionType("CATALOG_CLEANUP_BATCH").batchId("batch-1").summary("Tìm thấy 2 việc").build());

        mockMvc.perform(post("/api/admin/ai/catalog-cleanup").param("limit", "5").principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.batchId").value("batch-1"))
                .andExpect(jsonPath("$.result.actionType").value("CATALOG_CLEANUP_BATCH"));
    }

    @Test
    @DisplayName("POST /api/admin/ai/proposals/batches/{id}/execute?actionType=DELETE_SONG - duyệt theo loại")
    void testExecuteBatchByType() throws Exception {
        when(proposalService.executeBatch("batch-1", com.devteria.identityservice.enums.ActionType.DELETE_SONG, "admin_minh"))
                .thenReturn(com.devteria.identityservice.dto.response.BatchExecutionResultDto.builder()
                        .batchId("batch-1").requested(2).succeeded(2).failed(0).items(List.of()).build());

        mockMvc.perform(post("/api/admin/ai/proposals/batches/batch-1/execute")
                        .param("actionType", "DELETE_SONG").principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Đã duyệt 2/2 đề xuất"))
                .andExpect(jsonPath("$.result.succeeded").value(2));
    }

    @Test
    @DisplayName("POST /api/admin/ai/proposals/batches/{id}/cancel - hủy cả lô")
    void testCancelBatch() throws Exception {
        when(proposalService.cancelBatch("batch-1", null, "admin_minh"))
                .thenReturn(com.devteria.identityservice.dto.response.BatchExecutionResultDto.builder()
                        .batchId("batch-1").requested(3).succeeded(3).failed(0).items(List.of()).build());

        mockMvc.perform(post("/api/admin/ai/proposals/batches/batch-1/cancel").principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Đã hủy 3 đề xuất"));
    }
}
