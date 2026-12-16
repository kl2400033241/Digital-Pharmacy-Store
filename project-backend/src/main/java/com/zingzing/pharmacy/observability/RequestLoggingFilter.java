package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Gives every request a correlation id: an incoming {@code X-Request-ID} that looks
 * safe is kept, anything else is replaced with a fresh UUID. The id goes into the
 * logging MDC (so LLM telemetry and log lines carry it) and back on the response,
 * and one structured JSON line per request is written to the "pharmacy.http"
 * logger. Only the method, path (never the query string), status, duration and
 * role are logged; the message is scrubbed of secrets as a second safeguard.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLoggingFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-ID";
    /** Request attribute the JWT filter sets to the caller's role. */
    public static final String ROLE_ATTRIBUTE = "zzp.role";
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._:-]{8,64}$");
    private static final Logger httpLog = LoggerFactory.getLogger("pharmacy.http");

    private final ObjectMapper mapper;
    private final MeterRegistry meters;

    public RequestLoggingFilter(ObjectMapper mapper, MeterRegistry meters) {
        this.mapper = mapper;
        this.meters = meters;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(HEADER);
        String requestId = incoming != null && SAFE_ID.matcher(incoming.trim()).matches() ? incoming.trim()
                : UUID.randomUUID().toString();
        long t0 = System.nanoTime();
        MDC.put(LlmTelemetryService.MDC_REQUEST_ID, requestId);
        response.setHeader(HEADER, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - t0) / 1_000_000;
            log(request, response, requestId, durationMs);
            MDC.remove(LlmTelemetryService.MDC_REQUEST_ID);
        }
    }

    private void log(HttpServletRequest request, HttpServletResponse response, String requestId, long durationMs) {
        Object role = request.getAttribute(ROLE_ATTRIBUTE);
        meters.counter("pharmacy.http.requests", "status", String.valueOf(response.getStatus() / 100) + "xx").increment();
        if (!httpLog.isInfoEnabled()) {
            return;
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("timestamp", Instant.now().toString());
        line.put("requestId", requestId);
        line.put("method", request.getMethod());
        line.put("path", request.getRequestURI());
        line.put("status", response.getStatus());
        line.put("durationMs", durationMs);
        line.put("role", role == null ? "ANONYMOUS" : role.toString());
        try {
            httpLog.info(SecretScrubber.scrub(mapper.writeValueAsString(line)));
        } catch (IOException e) {
            httpLog.info("{\"requestId\":\"{}\",\"status\":{}}", requestId, response.getStatus());
        }
    }
}
