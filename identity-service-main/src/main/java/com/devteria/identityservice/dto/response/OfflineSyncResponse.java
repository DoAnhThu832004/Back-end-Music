package com.devteria.identityservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Kết quả đối chiếu bài đang lưu offline trên máy với dữ liệu server.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OfflineSyncResponse {
    /** Bài vẫn còn: metadata mới nhất để app cập nhật tên, ảnh, nghệ sĩ. */
    private List<SongResponse> availableSongs;
    /** Bài đã bị xóa / chặn / không còn tồn tại: app phải xóa bản tải. */
    private List<String> removedSongIds;
}
