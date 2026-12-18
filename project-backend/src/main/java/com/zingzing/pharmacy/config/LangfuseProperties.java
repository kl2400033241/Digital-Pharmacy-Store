package com.zingzing.pharmacy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Optional Langfuse tracing over OTLP/HTTP, configured only through environment variables:
 * LANGFUSE_BASE_URL (e.g. https://cloud.langfuse.com), LANGFUSE_PUBLIC_KEY, LANGFUSE_SECRET_KEY
 * and optionally LANGFUSE_ENABLED. Export runs when all three values are set, unless
 * LANGFUSE_ENABLED is "false". Missing values switch tracing off without any startup error.
 */
@ConfigurationProperties(prefix = "app.langfuse")
public record LangfuseProperties(String enabled, String baseUrl, String publicKey, String secretKey) {

    /** null = not set (decided by whether credentials are present). */
    public Boolean enabledFlag() {
        if (enabled == null || enabled.isBlank()) {
            return null;
        }
        String v = enabled.trim().toLowerCase(java.util.Locale.ROOT);
        return !(v.equals("false") || v.equals("0") || v.equals("no") || v.equals("off"));
    }

    @Override
    public String toString() {
        // Never print the keys (e.g. from a startup failure analyzer or debug log).
        return "LangfuseProperties[enabled=" + enabled + ", baseUrl=" + baseUrl + ", publicKey="
                + (publicKey == null || publicKey.isBlank() ? "unset" : "set") + ", secretKey="
                + (secretKey == null || secretKey.isBlank() ? "unset" : "set") + "]";
    }
}
