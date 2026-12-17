package com.zingzing.pharmacy.model;

import jakarta.persistence.*;
import org.hibernate.annotations.ColumnDefault;

import java.time.Instant;

/**
 * One assistant or prescription-scan invocation (an LLM call or a Fallback Mode run),
 * persisted so the admin observability views survive restarts. Rows are written only
 * after the reason has passed through the secret scrubber; no user identity is stored.
 */
@Entity
@Table(name = "llm_call_logs", indexes = {
        @Index(name = "idx_llm_call_logs_created_at", columnList = "created_at DESC"),
        @Index(name = "idx_llm_call_logs_task_status", columnList = "task, status"),
        @Index(name = "idx_llm_call_logs_request_id", columnList = "request_id"),
        @Index(name = "idx_llm_call_logs_total_tokens", columnList = "total_tokens DESC")
})
public class LlmCallLog {

    /** The telemetry call id (UUID) returned to the client as callId. */
    @Id
    @Column(length = 36, nullable = false, updatable = false)
    private String id;

    @Column(name = "request_id", length = 64)
    private String requestId;

    @Column(nullable = false, length = 32)
    private String task;

    @Column(nullable = false, length = 64)
    private String model;

    @Column(nullable = false, length = 24)
    private String status;

    @Column(name = "latency_ms", nullable = false)
    private long latencyMs;

    @ColumnDefault("0")
    @Column(name = "input_tokens", nullable = false)
    private int inputTokens;

    @ColumnDefault("0")
    @Column(name = "output_tokens", nullable = false)
    private int outputTokens;

    @ColumnDefault("0")
    @Column(name = "total_tokens", nullable = false)
    private int totalTokens;

    @ColumnDefault("0")
    @Column(name = "matched_count", nullable = false)
    private int matchedCount;

    @ColumnDefault("0")
    @Column(name = "unresolved_count", nullable = false)
    private int unresolvedCount;

    @Column(length = 300)
    private String reason;

    @Column(name = "langfuse_trace_id", length = 32)
    private String langfuseTraceId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public String getTask() { return task; }
    public void setTask(String task) { this.task = task; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(long latencyMs) { this.latencyMs = latencyMs; }
    public int getInputTokens() { return inputTokens; }
    public void setInputTokens(int inputTokens) { this.inputTokens = inputTokens; }
    public int getOutputTokens() { return outputTokens; }
    public void setOutputTokens(int outputTokens) { this.outputTokens = outputTokens; }
    public int getTotalTokens() { return totalTokens; }
    public void setTotalTokens(int totalTokens) { this.totalTokens = totalTokens; }
    public int getMatchedCount() { return matchedCount; }
    public void setMatchedCount(int matchedCount) { this.matchedCount = matchedCount; }
    public int getUnresolvedCount() { return unresolvedCount; }
    public void setUnresolvedCount(int unresolvedCount) { this.unresolvedCount = unresolvedCount; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getLangfuseTraceId() { return langfuseTraceId; }
    public void setLangfuseTraceId(String langfuseTraceId) { this.langfuseTraceId = langfuseTraceId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
