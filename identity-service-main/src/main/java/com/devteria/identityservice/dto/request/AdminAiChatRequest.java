package com.devteria.identityservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminAiChatRequest {
    @NotBlank(message = "Nội dung câu lệnh không được để trống")
    private String message;

    /**
     * Mã cuộc trò chuyện do client sinh (UUID). Các lượt cùng conversationId được nhớ ngữ cảnh.
     * Để trống: dùng cuộc trò chuyện mặc định của admin.
     */
    @Size(max = 64, message = "conversationId tối đa 64 ký tự")
    private String conversationId;

    public AdminAiChatRequest(String message) {
        this.message = message;
    }
}
