package com.devteria.identityservice.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * Đọc luồng Server-Sent Events của Gemini ":streamGenerateContent?alt=sse".
 * Mỗi sự kiện gồm một hoặc nhiều dòng "data: {...}" và kết thúc bằng một dòng trống.
 * Mỗi sự kiện là một GenerateContentResponse hoàn chỉnh (một phần của câu trả lời).
 */
public final class GeminiSseParser {

    private GeminiSseParser() {}

    public static void parse(InputStream in, ObjectMapper objectMapper, Consumer<JsonNode> onChunk) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                dispatch(data, objectMapper, onChunk);
                continue;
            }
            if (line.startsWith("data:")) {
                if (!data.isEmpty()) {
                    data.append('\n');
                }
                data.append(line.substring(5).stripLeading());
            }
            // Bỏ qua các dòng "event:", "id:", ":comment"
        }
        dispatch(data, objectMapper, onChunk);
    }

    private static void dispatch(StringBuilder data, ObjectMapper objectMapper, Consumer<JsonNode> onChunk) throws IOException {
        if (data.isEmpty()) {
            return;
        }
        String payload = data.toString().trim();
        data.setLength(0);
        if (payload.isEmpty() || "[DONE]".equals(payload)) {
            return;
        }
        onChunk.accept(objectMapper.readTree(payload));
    }
}
