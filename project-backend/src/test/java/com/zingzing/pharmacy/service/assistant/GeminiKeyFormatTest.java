package com.zingzing.pharmacy.service.assistant;

import com.zingzing.pharmacy.service.assistant.GeminiClient.GeminiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GeminiKeyFormatTest {

    // Obviously fake fixtures with the right shape; never real keys.
    private static final String LEGACY = ("AIza" + "Example-Fake_Key000000000000000000000000").substring(0, 39);
    private static final String AUTH = ("AQ." + "Example-Fake_Key0000000000000000000000000000000000000000").substring(0, 53);

    @Test
    void acceptsLegacyAndAuthKeyFormats() {
        assertThat(LEGACY).hasSize(39);
        assertThat(AUTH).hasSize(53);
        assertThat(GeminiClient.isValidApiKey(LEGACY)).isTrue();
        assertThat(GeminiClient.isValidApiKey(AUTH)).isTrue();
    }

    @Test
    void rejectsMalformedKeys() {
        assertThat(GeminiClient.isValidApiKey(null)).isFalse();
        assertThat(GeminiClient.isValidApiKey("")).isFalse();
        assertThat(GeminiClient.isValidApiKey(LEGACY + "x")).isFalse();
        assertThat(GeminiClient.isValidApiKey(LEGACY.substring(0, 38))).isFalse();
        assertThat(GeminiClient.isValidApiKey("AQ.tooShort")).isFalse();
        assertThat(GeminiClient.isValidApiKey(AUTH.replace("AQ.", "AQ-"))).isFalse();
        assertThat(GeminiClient.isValidApiKey(AUTH + ".extra")).isFalse();
        assertThat(GeminiClient.isValidApiKey(" " + AUTH)).isFalse();
        assertThat(GeminiClient.isValidApiKey("ya29.a0AfH6SMBx" + "x".repeat(40))).isFalse(); // OAuth access token
    }

    @Test
    void hintRevealsOnlyFormatPrefixAndLastFourCharacters() {
        assertThat(GeminiClient.keyHint(AUTH)).isEqualTo("AQ.••••" + AUTH.substring(49));
        assertThat(GeminiClient.keyHint(LEGACY)).isEqualTo("AIza••••" + LEGACY.substring(35));
        assertThat(GeminiClient.keyHint("short")).isNull();
    }

    @Test
    void rejectionMessagesExplainGoogleErrorReasons() {
        assertThat(AssistantService.rejectionMessage(new GeminiException(401, "x", null, "ACCESS_TOKEN_TYPE_UNSUPPORTED")))
                .contains("restricted to the Gemini API").contains("Generative Language API");
        assertThat(AssistantService.rejectionMessage(new GeminiException(403, "x", null, "SERVICE_DISABLED")))
                .contains("disabled");
        assertThat(AssistantService.rejectionMessage(new GeminiException(400, "API key not valid", null, "API_KEY_INVALID")))
                .contains("invalid");
        assertThat(AssistantService.rejectionMessage(new GeminiException(401, "x", null, null)))
                .contains("rejected the API key").contains("built-in assistant");
    }
}
