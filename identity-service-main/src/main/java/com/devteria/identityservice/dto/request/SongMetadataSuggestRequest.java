package com.devteria.identityservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class SongMetadataSuggestRequest {
    /** Tên bài hoặc tên file nhạc, vd. "Sơn Tùng M-TP - Lạc Trôi (Official MV).mp3". */
    @NotBlank
    @Size(max = 200)
    private String input;

    /** Tên nghệ sĩ nếu Admin đã biết (tùy chọn). */
    @Size(max = 200)
    private String artistHint;
}
