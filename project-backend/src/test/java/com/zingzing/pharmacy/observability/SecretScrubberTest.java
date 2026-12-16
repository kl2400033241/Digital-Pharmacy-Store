package com.zingzing.pharmacy.observability;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SecretScrubberTest {

    @Test
    void masksHeadersFieldsKeysTokensAndEmails() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1c2VyQGV4YW1wbGUuY29tIn0.c2lnbmF0dXJlLXNpZ25hdHVyZQ";
        String legacyKey = "AI" + "zaSyA1234567890abcdefghijklmnopqrstu";
        String authKey = "AQ." + "Ab8RN6Kq2xYz_abcdefghij0123456789klmnop";
        String raw = "Authorization: Bearer " + jwt + "\n"
                + "x-goog-api-key: " + legacyKey + "\n"
                + "{\"password\":\"Hunter2!\",\"token\":\"tok-123456\",\"apiKey\":\"" + authKey + "\"}\n"
                + "DB_PASSWORD=Zzp-secret-value MCP_SERVER_TOKEN=abcdef123456 jwt_secret=s3cr3t\n"
                + "contact jane.doe@example.com about " + authKey + " and " + legacyKey;

        String s = SecretScrubber.scrub(raw);

        assertThat(s).doesNotContain(jwt).doesNotContain(legacyKey).doesNotContain(authKey)
                .doesNotContain("Hunter2!").doesNotContain("tok-123456").doesNotContain("Zzp-secret-value")
                .doesNotContain("abcdef123456").doesNotContain("s3cr3t").doesNotContain("jane.doe@example.com");
        assertThat(s).contains("Authorization: ***").contains("x-goog-api-key: ***").contains("\"password\":\"***\"")
                .contains("AIza***").contains("AQ.***");
    }

    @Test
    void leavesOrdinaryTextAloneAndSanitizesReasons() {
        String plain = "{\"requestId\":\"abc-123\",\"method\":\"GET\",\"path\":\"/api/medicines\",\"status\":200}";
        assertThat(SecretScrubber.scrub(plain)).isEqualTo(plain);
        assertThat(SecretScrubber.sanitizeReason("HTTP 401\nAPI key AI" + "zaSyA1234567890abcdefghijklmnopqrstu invalid", 40))
                .doesNotContain("\n").doesNotContain("AIzaSyA1234567890").hasSizeLessThanOrEqualTo(41);
        assertThat(SecretScrubber.sanitizeReason("  ", 10)).isNull();
    }
}
