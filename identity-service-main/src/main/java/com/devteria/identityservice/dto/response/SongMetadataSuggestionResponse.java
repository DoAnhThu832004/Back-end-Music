package com.devteria.identityservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Gợi ý điền sẵn form "Thêm bài hát" của Admin. Admin vẫn là người bấm lưu.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SongMetadataSuggestionResponse {
    /** Tên bài đã làm sạch (bỏ đuôi file, "(Official MV)", tách khỏi tên nghệ sĩ). */
    private String name;
    private String description;
    private List<String> genreIds;
    private List<String> genreNames;
    private List<String> moods;
    /** Nghệ sĩ đã khớp được với DB (theo tên chuẩn hóa). */
    private List<ArtistRef> artists;
    /** Tên nghệ sĩ đọc được nhưng chưa có trong DB: Admin cần tạo hồ sơ trước. */
    private List<String> unmatchedArtistNames;
    /** false khi Gemini lỗi / quá tải: chỉ có phần tách tên, không có mô tả và thể loại. */
    private boolean aiAvailable;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ArtistRef {
        private String id;
        private String name;
    }
}
