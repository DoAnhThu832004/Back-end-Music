package com.devteria.identityservice.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GeminiSseParserTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private List<JsonNode> parse(String body) throws Exception {
        List<JsonNode> chunks = new ArrayList<>();
        GeminiSseParser.parse(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), objectMapper, chunks::add);
        return chunks;
    }

    @Test
    @DisplayName("Tách đúng từng sự kiện, bỏ qua comment / event, giữ tiếng Việt")
    void parsesEventsInOrder() throws Exception {
        String body = ": keep-alive\n"
                + "data: {\"n\":1,\"t\":\"Xin chào\"}\n\n"
                + "event: message\n"
                + "data: {\"n\":2}\n\n";

        List<JsonNode> chunks = parse(body);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).get("t").asText()).isEqualTo("Xin chào");
        assertThat(chunks.get(1).get("n").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("Ghép nhiều dòng data của cùng một sự kiện và xử lý sự kiện cuối không có dòng trống")
    void joinsMultiLineDataAndFlushesAtEof() throws Exception {
        String body = "data: {\"a\":\n"
                + "data: 1}\n\n"
                + "data: {\"b\":2}";

        List<JsonNode> chunks = parse(body);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).get("a").asInt()).isEqualTo(1);
        assertThat(chunks.get(1).get("b").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("Thân rỗng không sinh sự kiện nào")
    void emptyBody() throws Exception {
        assertThat(parse("")).isEmpty();
    }
}
