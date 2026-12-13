package com.devteria.identityservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Link để app tải file nhạc thẳng từ CDN (không đi qua server).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DownloadTicketResponse {
    private String songId;
    private String url;
    private String fileName;
    private String mimeType;
}
