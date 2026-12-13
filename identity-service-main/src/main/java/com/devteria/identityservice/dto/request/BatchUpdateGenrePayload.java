package com.devteria.identityservice.dto.request;

import lombok.*;

import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BatchUpdateGenrePayload {
    private String sourceGenreId;
    private String sourceGenreName;
    private String targetGenreId;
    private String targetGenreName;
    private List<String> frozenSongIds;
    private Integer affectedCount;
    private String reason;
}
