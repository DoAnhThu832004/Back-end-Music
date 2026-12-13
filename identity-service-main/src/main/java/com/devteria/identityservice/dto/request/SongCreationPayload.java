package com.devteria.identityservice.dto.request;

import lombok.*;

import java.time.LocalDateTime;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SongCreationPayload {
    private String name;
    private String artistId;
    private List<String> artistIds;
    private String genreId;
    private String description;
    private LocalDateTime releasedDate;

    public String getEffectiveArtistId() {
        if (artistId != null && !artistId.isBlank()) return artistId;
        if (artistIds != null && !artistIds.isEmpty()) return artistIds.get(0);
        return null;
    }
}
