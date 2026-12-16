package com.zingzing.pharmacy.observability;

/** Outcome of one LLM call or built-in (Fallback Mode) run. */
public enum LlmStatus {
    /** The engine answered and every requested item resolved. */
    SUCCESS,
    /** An LLM was configured but the built-in engine had to answer instead. */
    FALLBACK,
    /** The provider answered HTTP 429. */
    RATE_LIMITED,
    /** The provider rejected the API key (401/403, invalid or unsupported key). */
    AUTH_ERROR,
    /** The provider answered but the response was unusable (bad JSON, empty, non-retryable error). */
    PARSE_ERROR,
    /** The engine answered but matched nothing it was asked about. */
    LOW_CONFIDENCE;

    public boolean isProviderFailure() {
        return this == RATE_LIMITED || this == AUTH_ERROR || this == PARSE_ERROR;
    }
}
