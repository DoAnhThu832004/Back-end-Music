package com.devteria.identityservice.controller;

import com.devteria.identityservice.dto.request.AdminAiChatRequest;
import com.devteria.identityservice.dto.request.ApiResponse;
import com.devteria.identityservice.dto.request.DisambiguateSelectRequest;
import com.devteria.identityservice.dto.request.PatchProposalRequest;
import com.devteria.identityservice.dto.response.AdminActionCardDto;
import com.devteria.identityservice.dto.response.AdminAiChatResponse;
import com.devteria.identityservice.dto.response.BatchExecutionResultDto;
import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.service.AdminActionProposalService;
import com.devteria.identityservice.service.AiAdminAgentOrchestrator;
import com.devteria.identityservice.service.CatalogStewardService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * Controller chuyên biệt phục vụ tính năng AI Admin Co-pilot (Quản trị viên âm nhạc thông minh).
 * Yêu cầu quyền ROLE_ADMIN cho mọi yêu cầu.
 */
@RestController
@RequestMapping("/api/admin/ai")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
@Slf4j
public class AiAdminController {

    private final AiAdminAgentOrchestrator aiAdminAgentOrchestrator;
    private final AdminActionProposalService proposalService;
    private final CatalogStewardService catalogStewardService;

    /**
     * 1. Chat với AI Agent Co-pilot & sinh Action Cards
     */
    @PostMapping("/chat")
    public ApiResponse<AdminAiChatResponse> handleAdminChat(
            @RequestBody @Valid AdminAiChatRequest request,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        log.info("[AI Admin Controller] Admin '{}' gửi câu lệnh: {}", adminUsername, request.getMessage());

        AdminAiChatResponse response = aiAdminAgentOrchestrator.processAdminMessage(
                request.getMessage(), adminUsername, request.getConversationId());
        return ApiResponse.<AdminAiChatResponse>builder()
                .code(1000)
                .message("Xử lý yêu cầu thành công")
                .result(response)
                .build();
    }

    /**
     * Xóa ngữ cảnh của một cuộc trò chuyện (admin bấm "cuộc trò chuyện mới").
     */
    @DeleteMapping("/chat/conversations/{conversationId}")
    public ApiResponse<String> clearConversation(
            @PathVariable String conversationId,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        aiAdminAgentOrchestrator.clearConversation(adminUsername, conversationId);
        return ApiResponse.<String>builder()
                .code(1000)
                .message("Đã xóa ngữ cảnh cuộc trò chuyện")
                .result(conversationId)
                .build();
    }

    /**
     * 2. Chỉnh sửa bản nháp đề xuất (Khi proposal còn PENDING)
     */
    @PatchMapping("/proposals/{proposalId}")
    public ApiResponse<AdminActionCardDto> patchProposal(
            @PathVariable("proposalId") String proposalId,
            @RequestBody @Valid PatchProposalRequest patchRequest,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        log.info("[AI Admin Controller] Admin '{}' chỉnh sửa proposal ID='{}'", adminUsername, proposalId);

        AdminActionCardDto updatedCard = proposalService.patchPendingProposal(proposalId, patchRequest, adminUsername);
        return ApiResponse.<AdminActionCardDto>builder()
                .code(1000)
                .message("Đã cập nhật bản nháp đề xuất")
                .result(updatedCard)
                .build();
    }

    /**
     * 3. Hủy bỏ đề xuất (Chuyển sang CANCELLED)
     */
    @PostMapping("/proposals/{proposalId}/cancel")
    public ApiResponse<String> cancelProposal(
            @PathVariable("proposalId") String proposalId,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        log.info("[AI Admin Controller] Admin '{}' hủy proposal ID='{}'", adminUsername, proposalId);

        proposalService.cancelProposal(proposalId, adminUsername);
        return ApiResponse.<String>builder()
                .code(1000)
                .message("Đã hủy bỏ đề xuất thành công")
                .result("Proposal cancelled")
                .build();
    }

    /**
     * 4. Chọn bài hát cụ thể từ Thẻ phân giải trùng tên (Disambiguation Card)
     */
    @PostMapping("/disambiguate")
    public ApiResponse<AdminActionCardDto> resolveDisambiguation(
            @RequestBody @Valid DisambiguateSelectRequest request,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        log.info("[AI Admin Controller] Admin '{}' chọn bài hát ID='{}' để {}",
                adminUsername, request.getSelectedSongId(), request.getIntentAction());

        AdminActionCardDto actionCard = proposalService.createProposalFromSelectedSong(request, adminUsername);
        return ApiResponse.<AdminActionCardDto>builder()
                .code(1000)
                .message("Đã tạo đề xuất từ bài hát được chọn")
                .result(actionCard)
                .build();
    }

    /**
     * 5. Cổng thực thi duy nhất (Single Execution Gateway)
     * Client chỉ gửi proposalId và file nhị phân đính kèm nếu cần, không gửi tham số nghiệp vụ.
     */
    @PostMapping(value = "/execute-action", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Object> executeConfirmedAction(
            @RequestParam("proposalId") String proposalId,
            @RequestParam(value = "audio", required = false) MultipartFile audio,
            @RequestParam(value = "image", required = false) MultipartFile image,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        log.info("[AI Admin Controller] Admin '{}' thực thi proposal ID='{}'", adminUsername, proposalId);

        Object result = proposalService.executeProposal(proposalId, audio, image, adminUsername);
        return ApiResponse.builder()
                .code(1000)
                .message("Thực thi đề xuất quản trị thành công")
                .result(result)
                .build();
    }

    /**
     * 6. Catalog Steward: quét kho nhạc và gom lỗi dữ liệu thành một lô đề xuất (không sửa gì cho tới khi Admin duyệt).
     */
    @PostMapping("/catalog-cleanup")
    public ApiResponse<AdminActionCardDto> runCatalogCleanup(
            @RequestParam(value = "limit", required = false) Integer limit,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        log.info("[AI Admin Controller] Admin '{}' chạy Catalog Steward (limit={})", adminUsername, limit);
        return ApiResponse.<AdminActionCardDto>builder()
                .code(1000)
                .message("Đã quét kho nhạc")
                .result(catalogStewardService.scan(adminUsername, limit))
                .build();
    }

    /**
     * 7. Duyệt tất cả đề xuất trong lô, hoặc chỉ các đề xuất cùng loại (actionType = UPDATE_SONG / DELETE_SONG).
     */
    @PostMapping("/proposals/batches/{batchId}/execute")
    public ApiResponse<BatchExecutionResultDto> executeBatch(
            @PathVariable("batchId") String batchId,
            @RequestParam(value = "actionType", required = false) ActionType actionType,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        log.info("[AI Admin Controller] Admin '{}' duyệt lô '{}' (loại={})", adminUsername, batchId, actionType);
        BatchExecutionResultDto result = proposalService.executeBatch(batchId, actionType, adminUsername);
        return ApiResponse.<BatchExecutionResultDto>builder()
                .code(1000)
                .message(String.format("Đã duyệt %d/%d đề xuất", result.getSucceeded(), result.getRequested()))
                .result(result)
                .build();
    }

    /**
     * 8. Hủy tất cả đề xuất trong lô (hoặc chỉ các đề xuất cùng loại).
     */
    @PostMapping("/proposals/batches/{batchId}/cancel")
    public ApiResponse<BatchExecutionResultDto> cancelBatch(
            @PathVariable("batchId") String batchId,
            @RequestParam(value = "actionType", required = false) ActionType actionType,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        BatchExecutionResultDto result = proposalService.cancelBatch(batchId, actionType, adminUsername);
        return ApiResponse.<BatchExecutionResultDto>builder()
                .code(1000)
                .message(String.format("Đã hủy %d đề xuất", result.getSucceeded()))
                .result(result)
                .build();
    }
}
