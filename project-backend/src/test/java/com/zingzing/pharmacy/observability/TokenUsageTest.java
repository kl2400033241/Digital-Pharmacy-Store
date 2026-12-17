package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenUsageTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private TokenUsage parse(String json) throws Exception {
        return TokenUsage.fromGemini(mapper.readTree(json));
    }

    @Test
    void readsGeminiUsageMetadata() throws Exception {
        assertThat(parse("""
                {"candidates":[],"usageMetadata":{"promptTokenCount":812,"candidatesTokenCount":64,
                 "totalTokenCount":900,"thoughtsTokenCount":24}}"""))
                .isEqualTo(new TokenUsage(812, 64, 900));
    }

    @Test
    void missingFieldsCountAsZeroAndTotalFallsBackToTheSum() throws Exception {
        assertThat(parse("{\"usageMetadata\":{\"promptTokenCount\":100,\"candidatesTokenCount\":25}}"))
                .isEqualTo(new TokenUsage(100, 25, 125));
        assertThat(parse("{\"usageMetadata\":{\"promptTokenCount\":100}}")).isEqualTo(new TokenUsage(100, 0, 100));
    }

    @Test
    void noUsageMeansZero() throws Exception {
        assertThat(parse("{\"candidates\":[]}")).isEqualTo(TokenUsage.NONE);
        assertThat(parse("{\"error\":{\"code\":429}}")).isEqualTo(TokenUsage.NONE);
        assertThat(parse("{\"usageMetadata\":\"oops\"}")).isEqualTo(TokenUsage.NONE);
        assertThat(parse("{\"usageMetadata\":{\"promptTokenCount\":\"many\",\"candidatesTokenCount\":-5}}"))
                .isEqualTo(TokenUsage.NONE);
        assertThat(TokenUsage.fromGemini(null)).isEqualTo(TokenUsage.NONE);
        assertThat(TokenUsage.orNone(null)).isEqualTo(TokenUsage.NONE);
        assertThat(TokenUsage.NONE.isEmpty()).isTrue();
        assertThat(new TokenUsage(-1, -2, -3)).isEqualTo(TokenUsage.NONE);
    }
}
