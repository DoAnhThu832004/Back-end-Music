package com.devteria.identityservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Kết quả "Duyệt tất cả" / "Hủy tất cả" một lô đề xuất. Mỗi đề xuất chạy độc lập:
 * một bài lỗi (vd. dữ liệu đã bị sửa từ lúc tạo đề xuất) không làm hỏng các bài còn lại.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchExecutionResultDto {
    private String batchId;
    private int requested;
    private int succeeded;
    private int failed;
    private List<CatalogCleanupItemDto> items;
}
