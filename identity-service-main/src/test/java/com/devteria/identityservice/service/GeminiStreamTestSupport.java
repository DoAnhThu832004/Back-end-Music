package com.devteria.identityservice.service;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Giả lập Gemini streamGenerateContent (SSE) cho các test dùng RestClient mock.
 * Mỗi lần orchestrator gọi exchange(...), helper lấy "phản hồi" từ responseSpec.body(String.class)
 * (giữ nguyên cách các test cũ stub: thenReturn / thenThrow / thenAnswer có sleep)
 * rồi phát lại dưới dạng luồng SSE: "data: {json}\n\n".
 */
final class GeminiStreamTestSupport {

    private GeminiStreamTestSupport() {}

    static void routeExchangeThroughBodyStub(RestClient.RequestBodySpec bodySpec, RestClient.ResponseSpec responseSpec) {
        when(bodySpec.exchange(any(), anyBoolean())).thenAnswer(inv -> {
            RestClient.RequestHeadersSpec.ExchangeFunction<?> fn = inv.getArgument(0);
            String json = responseSpec.body(String.class);
            return fn.exchange(mock(HttpRequest.class), sseResponse(json == null ? List.of() : List.of(json)));
        });
    }

    /** Một phản hồi HTTP 200 có thân là các sự kiện SSE (mỗi phần tử là một chunk JSON). */
    static RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse sseResponse(List<String> jsonChunks) throws IOException {
        StringBuilder body = new StringBuilder();
        for (String chunk : jsonChunks) {
            if (chunk != null && !chunk.isBlank()) {
                body.append("data: ").append(chunk).append("\n\n");
            }
        }
        RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response =
                mock(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse.class);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK);
        when(response.getHeaders()).thenReturn(new HttpHeaders());
        when(response.getBody()).thenReturn(new ByteArrayInputStream(body.toString().getBytes(StandardCharsets.UTF_8)));
        return response;
    }
}
