package com.zingzing.pharmacy.observability;

import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import com.zingzing.pharmacy.dto.ObservabilityDtos.TokenTotals;
import com.zingzing.pharmacy.model.LlmCallLog;
import com.zingzing.pharmacy.repository.LlmCallLogRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.criteria.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PostgreSQL persistence for LLM call telemetry (table {@code llm_call_logs}).
 * <p>
 * Writes are queued and run on one background thread, so a slow or unavailable
 * database never delays or fails a chat reply or a prescription scan: a failed
 * write is logged (without the row's content) and counted in
 * {@code pharmacy.llm.persist.failures}. Reads return {@link Optional#empty()} when the
 * database cannot answer, and callers fall back to the in-memory window.
 * Every row is scrubbed again before it is written, so secrets cannot reach the table
 * even if a caller skipped the scrubber.
 */
@Component
public class LlmCallLogStore {

    static final int QUEUE_CAPACITY = 2000;
    static final int MAX_REASON = 300;
    private static final Logger log = LoggerFactory.getLogger(LlmCallLogStore.class);

    private final LlmCallLogRepository repository;
    private final MeterRegistry meters;
    private final ThreadPoolExecutor writer;

    public LlmCallLogStore(LlmCallLogRepository repository, MeterRegistry meters) {
        this.repository = repository;
        this.meters = meters;
        AtomicInteger n = new AtomicInteger();
        this.writer = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, "llm-call-log-writer-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
    }

    // ---------- writes ----------

    /** Queues the call for persistence. Never throws and never blocks on the database. */
    public void save(LlmCallDto call) {
        if (call == null) {
            return;
        }
        try {
            writer.execute(() -> write(call));
        } catch (RejectedExecutionException e) {
            failed("queue_full", e);
        } catch (RuntimeException e) {
            failed("enqueue", e);
        }
    }

    private void write(LlmCallDto call) {
        try {
            repository.save(toEntity(call));
        } catch (RuntimeException e) {
            failed("write", e);
        }
    }

    private void failed(String stage, Exception e) {
        // The exception class only: messages from the driver can echo SQL parameters.
        log.warn("LLM call log not persisted ({}): {}", stage, e.getClass().getSimpleName());
        try {
            meters.counter("pharmacy.llm.persist.failures", "stage", stage).increment();
        } catch (RuntimeException ignored) {
            // metrics must not turn a logging problem into a request failure
        }
    }

    /** Waits until every write queued so far has run (tests, shutdown). */
    public boolean flush(Duration timeout) {
        try {
            writer.submit(() -> { }).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException | RejectedExecutionException e) {
            return false;
        }
    }

    @PreDestroy
    void shutdown() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("LLM call log writer stopped with {} row(s) unsaved", writer.getQueue().size());
                writer.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            writer.shutdownNow();
        }
    }

    static LlmCallLog toEntity(LlmCallDto call) {
        LlmCallLog row = new LlmCallLog();
        row.setId(call.id());
        row.setRequestId(clip(SecretScrubber.scrub(call.requestId()), 64));
        row.setTask((call.task() == null ? LlmTask.GENERAL_CHAT : call.task()).id());
        row.setModel(clip(call.model() == null ? LlmTelemetryService.BUILT_IN : call.model(), 64));
        row.setStatus(call.status().name());
        row.setLatencyMs(Math.max(0, call.latencyMs()));
        row.setInputTokens(Math.max(0, call.inputTokens()));
        row.setOutputTokens(Math.max(0, call.outputTokens()));
        row.setTotalTokens(Math.max(0, call.totalTokens()));
        row.setMatchedCount(Math.max(0, call.matchedItems()));
        row.setUnresolvedCount(Math.max(0, call.unresolvedItems()));
        row.setReason(SecretScrubber.sanitizeReason(call.reason(), MAX_REASON - 1));
        row.setLangfuseTraceId(clip(call.langfuseTraceId(), 32));
        row.setCreatedAt(call.timestamp());
        return row;
    }

    static LlmCallDto toDto(LlmCallLog row) {
        LlmTask task;
        try {
            task = LlmTask.parse(row.getTask());
        } catch (IllegalArgumentException e) {
            task = null;
        }
        LlmStatus status;
        try {
            status = LlmStatus.valueOf(row.getStatus());
        } catch (IllegalArgumentException | NullPointerException e) {
            status = LlmStatus.PARSE_ERROR;
        }
        return new LlmCallDto(row.getId(), row.getCreatedAt(), row.getRequestId(), row.getModel(),
                task == null ? LlmTask.GENERAL_CHAT : task, row.getLatencyMs(), status, row.getMatchedCount(),
                row.getUnresolvedCount(), row.getReason(), null, row.getInputTokens(), row.getOutputTokens(),
                row.getTotalTokens(), row.getLangfuseTraceId());
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    // ---------- reads (empty = database unavailable) ----------

    /** Most recent first, optionally filtered by model (case-insensitive), status and task. */
    public Optional<List<LlmCallDto>> recent(String model, LlmStatus status, LlmTask task, int limit) {
        try {
            Specification<LlmCallLog> spec = (root, query, cb) -> {
                List<Predicate> where = new ArrayList<>();
                if (model != null && !model.isBlank()) {
                    where.add(cb.equal(cb.lower(root.get("model")), model.trim().toLowerCase(Locale.ROOT)));
                }
                if (status != null) {
                    where.add(cb.equal(root.get("status"), status.name()));
                }
                if (task != null) {
                    where.add(cb.equal(root.get("task"), task.id()));
                }
                return cb.and(where.toArray(Predicate[]::new));
            };
            PageRequest page = PageRequest.of(0, Math.max(1, limit), Sort.by(Sort.Direction.DESC, "createdAt"));
            return Optional.of(repository.findAll(spec, page).map(LlmCallLogStore::toDto).getContent());
        } catch (RuntimeException e) {
            failed("read", e);
            return Optional.empty();
        }
    }

    public Optional<LlmCallDto> find(String id) {
        try {
            return repository.findById(id).map(LlmCallLogStore::toDto);
        } catch (RuntimeException e) {
            failed("read", e);
            return Optional.empty();
        }
    }

    public Optional<TokenTotals> tokenTotals() {
        try {
            LlmCallLogRepository.TokenAggregate a = repository.tokenAggregate();
            if (a == null) {
                return Optional.empty();
            }
            double avg = a.getCalls() == 0 ? 0 : Math.round((double) a.getTotalTokens() / a.getCalls() * 10) / 10.0;
            return Optional.of(new TokenTotals(a.getCalls(), a.getCallsWithUsage(), a.getInputTokens(),
                    a.getOutputTokens(), a.getTotalTokens(), avg, true));
        } catch (RuntimeException e) {
            failed("read", e);
            return Optional.empty();
        }
    }
}
