package com.zingzing.pharmacy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app")
public record AppProperties(Security security, Seed seed, Mpi mpi, Assistant assistant) {

    public record Security(String jwtSecret, long jwtExpirationMinutes, List<String> corsAllowedOrigins) {
    }

    public record Seed(boolean enabled, String adminEmail, String adminPassword,
                       String userEmail, String userPassword) {
    }

    /**
     * Parallel MPI batch runner (mpi-db-server). Paths left empty are discovered
     * inside {@code home}: its .venv interpreter and the bundled mpiexec.
     */
    public record Mpi(boolean enabled, String home, String executable, String python, String script,
                      int defaultRanks, int maxRanks, int timeoutSeconds) {
    }

    /** Pharmacy assistant. The API key only ever comes from the environment or a user's in-memory session. */
    public record Assistant(String geminiApiKey, String geminiModel, String geminiBaseUrl,
                            int requestTimeoutSeconds, int maxRetries, int sessionIdleMinutes) {
    }
}
