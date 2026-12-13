package com.devteria.identityservice.dto.request;

import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SongDeletePayload {
    private String songId;
    private String songTitle;
    private String reason;
}
