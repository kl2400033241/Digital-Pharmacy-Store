package com.zingzing.pharmacy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app")
public record AppProperties(Security security, Seed seed, Assistant assistant, Prescriptions prescriptions,
                            Mcp mcp, Alerts alerts) {

    public record Security(String jwtSecret, long jwtExpirationMinutes, List<String> corsAllowedOrigins) {
    }

    public record Seed(boolean enabled, String adminEmail, String adminPassword,
                       String userEmail, String userPassword) {
    }

    /** Pharmacy assistant. The API key only ever comes from the environment or a user's in-memory session. */
    /**
     * requestTimeoutSeconds limits each text / chat call. visionTimeoutSeconds limits each prescription
     * image call, which takes much longer; visionBudgetSeconds caps all vision attempts of one scan together.
     */
    public record Assistant(String geminiApiKey, String geminiModel, String geminiBaseUrl,
                            int requestTimeoutSeconds, int maxRetries, int sessionIdleMinutes,
                            int visionTimeoutSeconds, int visionBudgetSeconds) {
    }

    /**
     * Prescription scanning. Images are processed in memory and never written to disk;
     * only a short-lived reference token is kept. ocrCommand is the local OCR binary
     * (tesseract) used in Fallback Mode; when it is missing the scan still completes
     * and every line is flagged for manual review.
     */
    public record Prescriptions(long maxBytes, int referenceTtlHours, String ocrCommand, int ocrTimeoutSeconds) {
    }

    /**
     * Model Context Protocol endpoint. With a token every call needs
     * "Authorization: Bearer token"; without one, only loopback clients are served,
     * and only when allowLocalWithoutToken is true (set it false in production).
     */
    public record Mcp(boolean enabled, String token, boolean allowLocalWithoutToken) {
    }

    /** Alert thresholds and delivery. webhookUrl is optional (ALERT_WEBHOOK_URL). */
    public record Alerts(String webhookUrl, int cooldownSeconds, int fallbackWindow, double fallbackRateThreshold,
                         int consecutiveFailures, long highLatencyMs) {
    }
}
