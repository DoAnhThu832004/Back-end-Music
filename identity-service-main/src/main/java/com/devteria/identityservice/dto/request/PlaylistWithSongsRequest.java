package com.devteria.identityservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Tạo playlist kèm danh sách bài trong MỘT request (thay cho 1 lần tạo + N lần thêm bài).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PlaylistWithSongsRequest {
    @NotBlank
    @Size(max = 100)
    private String title;

    @Size(max = 500)
    private String description;

    @NotEmpty
    @Size(max = 50)
    private List<String> songIds;
}
