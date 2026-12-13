package com.devteria.identityservice.dto.request;

import com.devteria.identityservice.enums.ActionType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DisambiguateSelectRequest {
    @NotBlank(message = "ID bài hát đã chọn không được để trống")
    private String selectedSongId;

    private String disambiguationId;

    @NotNull(message = "Hành động dự định không được để trống")
    private ActionType intentAction; // UPDATE_SONG hoặc DELETE_SONG

    private Map<String, Object> targetUpdates;
    private String reason;
}
