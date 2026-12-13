package com.devteria.identityservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Một đề xuất trong lô dọn kho nhạc (hiển thị dạng danh sách trên thẻ duyệt hàng loạt).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CatalogCleanupItemDto {
    private String proposalId;
    /** UPDATE_SONG (bổ sung mô tả/thể loại) hoặc DELETE_SONG (bài trùng). */
    private String actionType;
    /** MISSING_METADATA hoặc DUPLICATE. */
    private String issue;
    private String songId;
    private String songName;
    /** Mô tả ngắn thay đổi sẽ áp dụng, vd. "Thêm thể loại: Ballad; thêm mô tả". */
    private String change;
    /** Trạng thái sau khi duyệt/hủy: PENDING, EXECUTED, FAILED, CANCELLED, SKIPPED. */
    private String status;
    private String failureReason;
}
