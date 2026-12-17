package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Token counts of one LLM call, from Gemini's {@code usageMetadata}
 * ({@code promptTokenCount}, {@code candidatesTokenCount}, {@code totalTokenCount}).
 * Fallback Mode runs and failed calls that returned no usage metadata count as zero.
 */
public record TokenUsage(int inputTokens, int outputTokens, int totalTokens) {

    public static final TokenUsage NONE = new TokenUsage(0, 0, 0);

    public TokenUsage {
        inputTokens = Math.max(0, inputTokens);
        outputTokens = Math.max(0, outputTokens);
        totalTokens = Math.max(0, totalTokens);
    }

    public static TokenUsage orNone(TokenUsage usage) {
        return usage == null ? NONE : usage;
    }

    /**
     * Reads {@code usageMetadata} from a generateContent response. Missing fields count as 0;
     * a missing total is the sum of input and output (Gemini's total also includes thinking
     * and tool-prompt tokens, so a reported total is kept as is).
     */
    public static TokenUsage fromGemini(JsonNode response) {
        if (response == null) {
            return NONE;
        }
        JsonNode meta = response.path("usageMetadata");
        if (!meta.isObject()) {
            return NONE;
        }
        int in = count(meta, "promptTokenCount");
        int out = count(meta, "candidatesTokenCount");
        int total = meta.hasNonNull("totalTokenCount") ? count(meta, "totalTokenCount") : in + out;
        return new TokenUsage(in, out, total);
    }

    private static int count(JsonNode meta, String field) {
        JsonNode n = meta.get(field);
        if (n == null || !n.canConvertToLong()) {
            return 0;
        }
        long v = n.asLong();
        return v <= 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, v);
    }

    public boolean isEmpty() {
        return inputTokens == 0 && outputTokens == 0 && totalTokens == 0;
    }
}
