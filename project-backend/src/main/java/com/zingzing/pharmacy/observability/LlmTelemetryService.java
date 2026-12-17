package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.dto.ObservabilityDtos.*;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.service.assistant.GeminiClient;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Records every assistant and prescription-scan invocation (each LLM call and
 * each Fallback Mode run):
 * <ul>
 *   <li>in the PostgreSQL table {@code llm_call_logs} (queued, fail-safe; see {@link LlmCallLogStore}),
 *       so the admin views keep their history across restarts;</li>
 *   <li>in a bounded in-memory window that drives alerting and covers rows not yet written
 *       (or all reads while the database is unavailable);</li>
 *   <li>as a structured JSON log line on the "pharmacy.llm" logger and the Micrometer timer
 *       {@code pharmacy.llm.calls};</li>
 *   <li>optionally as a span exported to Langfuse ({@link LangfuseTracer}).</li>
 * </ul>
 * Aggregates per model and per task show which models do best at which tasks, where mistakes
 * happen and how many tokens each consumes. No API keys, tokens or personal data are stored:
 * reasons are scrubbed before anything is kept or exported, and the user is not recorded.
 */
@Service
public class LlmTelemetryService {

    public static final String BUILT_IN = "built-in-fallback";
    public static final String MDC_REQUEST_ID = "requestId";
    /** In-memory calls kept for alerting and for reads while the database is unavailable. */
    static final int CAPACITY = 500;
    /** Most recent persisted calls the model and mistake statistics are computed over. */
    static final int STATS_WINDOW = 2000;
    private static final int ALERT_WINDOW = 50;
    private static final int MAX_RATINGS = 5000;
    private static final Logger llmLog = LoggerFactory.getLogger("pharmacy.llm");

    private final Deque<LlmCallDto> buffer = new ArrayDeque<>();
    private final Map<String, String> feedback = new LinkedHashMap<>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_RATINGS;
        }
    };
    private final MeterRegistry meters;
    private final AlertService alerts;
    private final ObjectMapper mapper;
    private final LlmCallLogStore store;
    private final LangfuseTracer tracer;
    private long total;

    /** In-memory only, without persistence or tracing (unit tests). */
    public LlmTelemetryService(MeterRegistry meters, AlertService alerts, ObjectMapper mapper) {
        this(meters, alerts, mapper, null, null);
    }

    @Autowired
    public LlmTelemetryService(MeterRegistry meters, AlertService alerts, ObjectMapper mapper, LlmCallLogStore store,
                               LangfuseTracer tracer) {
        this.meters = meters;
        this.alerts = alerts;
        this.mapper = mapper;
        this.store = store;
        this.tracer = tracer;
    }

    // ---------- recording ----------

    /** A call that reported no token usage (Fallback Mode, errors, timeouts). */
    public LlmCallDto record(String model, LlmTask task, long latencyMs, LlmStatus status, int matchedItems,
                             int unresolvedItems, String reason) {
        return record(model, task, latencyMs, status, matchedItems, unresolvedItems, reason, TokenUsage.NONE);
    }

    public LlmCallDto record(String model, LlmTask task, long latencyMs, LlmStatus status, int matchedItems,
                             int unresolvedItems, String reason, TokenUsage usage) {
        String m = model == null || model.isBlank() ? BUILT_IN : model;
        LlmTask t = task == null ? LlmTask.GENERAL_CHAT : task;
        TokenUsage u = TokenUsage.orNone(usage);
        LlmCallDto call = new LlmCallDto(UUID.randomUUID().toString(), Instant.now(), MDC.get(MDC_REQUEST_ID), m, t,
                Math.max(0, latencyMs), status, Math.max(0, matchedItems), Math.max(0, unresolvedItems),
                SecretScrubber.sanitizeReason(reason, 240), null, u.inputTokens(), u.outputTokens(), u.totalTokens(),
                null);
        String traceId = tracer == null ? null : tracer.export(call);
        if (traceId != null) {
            call = call.withTraceId(traceId);
        }
        List<LlmCallDto> window;
        synchronized (this) {
            buffer.addLast(call);
            while (buffer.size() > CAPACITY) {
                buffer.removeFirst();
            }
            total++;
            window = lastN(ALERT_WINDOW);
        }
        Timer.builder("pharmacy.llm.calls")
                .description("Assistant and prescription-scan invocations per model, task and outcome")
                .tags("model", m, "task", t.id(), "status", status.name())
                .publishPercentiles(0.5, 0.95)
                .register(meters)
                .record(Duration.ofMillis(call.latencyMs()));
        if (call.totalTokens() > 0) {
            meters.counter("pharmacy.llm.tokens", "model", m, "task", t.id(), "type", "input").increment(call.inputTokens());
            meters.counter("pharmacy.llm.tokens", "model", m, "task", t.id(), "type", "output").increment(call.outputTokens());
        }
        log(call);
        if (store != null) {
            store.save(call);
        }
        alerts.onCall(call, window);
        return call;
    }

    private void log(LlmCallDto call) {
        if (!llmLog.isInfoEnabled()) {
            return;
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("event", "llm_call");
        line.put("timestamp", call.timestamp().toString());
        line.put("id", call.id());
        line.put("requestId", call.requestId());
        line.put("model", call.model());
        line.put("task", call.task().id());
        line.put("latencyMs", call.latencyMs());
        line.put("status", call.status().name());
        line.put("matchedItems", call.matchedItems());
        line.put("unresolvedItems", call.unresolvedItems());
        line.put("inputTokens", call.inputTokens());
        line.put("outputTokens", call.outputTokens());
        line.put("totalTokens", call.totalTokens());
        line.put("reason", call.reason());
        if (call.langfuseTraceId() != null) {
            line.put("langfuseTraceId", call.langfuseTraceId());
        }
        try {
            llmLog.info(mapper.writeValueAsString(line));
        } catch (JsonProcessingException e) {
            llmLog.info("{\"event\":\"llm_call\",\"id\":\"{}\"}", call.id());
        }
    }

    // ---------- feedback ----------

    /** Thumbs up / down on a recorded call. A thumbs-down raises a quality alert. */
    public LlmCallDto feedback(String callId, String rating, String comment, String role) {
        String r = rating.trim().toLowerCase(Locale.ROOT);
        LlmCallDto call;
        synchronized (this) {
            call = buffer.stream().filter(c -> c.id().equals(callId)).findFirst().orElse(null);
        }
        if (call == null && store != null) {
            call = store.find(callId).orElse(null);
        }
        if (call == null) {
            throw ApiException.notFound("That reply is too old to rate.");
        }
        synchronized (this) {
            feedback.put(callId, r);
        }
        meters.counter("pharmacy.llm.feedback", "model", call.model(), "task", call.task().id(), "rating", r).increment();
        if (r.equals("down")) {
            alerts.onNegativeFeedback(call, role, SecretScrubber.sanitizeReason(comment, 160));
        }
        return call.withFeedback(r);
    }

    // ---------- queries ----------

    /** Calls recorded since this process started, or every persisted call when the database answers. */
    public long totalRecorded() {
        long inMemory;
        synchronized (this) {
            inMemory = total;
        }
        long persisted = store == null ? 0 : store.tokenTotals().map(TokenTotals::calls).orElse(0L);
        return Math.max(inMemory, persisted);
    }

    /** Most recent first, optionally filtered by model, status and task. Survives restarts. */
    public List<LlmCallDto> recent(String model, LlmStatus status, LlmTask task, int limit) {
        int n = Math.max(1, Math.min(limit, CAPACITY));
        Predicate<LlmCallDto> filter = c -> (model == null || model.isBlank() || c.model().equalsIgnoreCase(model.trim()))
                && (status == null || c.status() == status) && (task == null || c.task() == task);
        List<LlmCallDto> persisted = store == null ? List.of() : store.recent(model, status, task, n).orElse(List.of());
        return merge(persisted, filter, n);
    }

    public TelemetrySummary summary() {
        List<LlmCallDto> calls = statsWindow();
        Collections.reverse(calls); // oldest first, as the aggregations expect
        Optional<TokenTotals> persisted = store == null ? Optional.empty() : store.tokenTotals();
        long inMemoryTotal;
        synchronized (this) {
            inMemoryTotal = total;
        }
        TokenTotals tokens = persisted.filter(t -> t.calls() >= calls.size()).orElseGet(() -> tokenTotals(calls));
        return new TelemetrySummary(Math.max(inMemoryTotal, tokens.calls()), persisted.isPresent() ? STATS_WINDOW : CAPACITY,
                modelStats(calls), mistakes(calls), alerts.active(), tokens, persisted.isPresent());
    }

    public List<ModelStats> modelStats() {
        List<LlmCallDto> calls = statsWindow();
        Collections.reverse(calls);
        return modelStats(calls);
    }

    /** Most recent calls (newest first) over the stats window: persisted rows plus any not yet written. */
    private List<LlmCallDto> statsWindow() {
        List<LlmCallDto> persisted = store == null ? List.of()
                : store.recent(null, null, null, STATS_WINDOW).orElse(List.of());
        return merge(persisted, c -> true, STATS_WINDOW);
    }

    /** In-memory calls first (they include rows still queued), then persisted ones; newest first. */
    private List<LlmCallDto> merge(List<LlmCallDto> persisted, Predicate<LlmCallDto> filter, int limit) {
        Map<String, String> ratings;
        List<LlmCallDto> memory;
        synchronized (this) {
            memory = new ArrayList<>(buffer);
            ratings = new HashMap<>(feedback);
        }
        Collections.reverse(memory);
        LinkedHashMap<String, LlmCallDto> byId = new LinkedHashMap<>();
        for (LlmCallDto c : memory) {
            if (filter.test(c)) {
                byId.put(c.id(), c);
            }
        }
        for (LlmCallDto c : persisted) {
            if (filter.test(c)) {
                byId.putIfAbsent(c.id(), c);
            }
        }
        List<LlmCallDto> list = new ArrayList<>(byId.size());
        for (LlmCallDto c : byId.values()) {
            String rating = ratings.get(c.id());
            list.add(Objects.equals(c.feedback(), rating) ? c : c.withFeedback(rating));
        }
        list.sort(Comparator.comparing(LlmCallDto::timestamp, Comparator.nullsLast(Comparator.reverseOrder())));
        return list.size() <= limit ? list : new ArrayList<>(list.subList(0, limit));
    }

    private List<LlmCallDto> lastN(int n) {
        List<LlmCallDto> list = new ArrayList<>(buffer);
        return list.size() <= n ? list : new ArrayList<>(list.subList(list.size() - n, list.size()));
    }

    // ---------- aggregation ----------

    static TokenTotals tokenTotals(List<LlmCallDto> calls) {
        long in = calls.stream().mapToLong(LlmCallDto::inputTokens).sum();
        long out = calls.stream().mapToLong(LlmCallDto::outputTokens).sum();
        long tot = calls.stream().mapToLong(LlmCallDto::totalTokens).sum();
        long withUsage = calls.stream().filter(c -> c.totalTokens() > 0).count();
        double avg = calls.isEmpty() ? 0 : Math.round((double) tot / calls.size() * 10) / 10.0;
        return new TokenTotals(calls.size(), withUsage, in, out, tot, avg, false);
    }

    static List<ModelStats> modelStats(List<LlmCallDto> calls) {
        Map<String, List<LlmCallDto>> byModel = calls.stream()
                .collect(Collectors.groupingBy(LlmCallDto::model, TreeMap::new, Collectors.toList()));
        List<ModelStats> result = new ArrayList<>();
        byModel.forEach((model, list) -> {
            Map<LlmTask, List<LlmCallDto>> byTask = list.stream()
                    .collect(Collectors.groupingBy(LlmCallDto::task, () -> new EnumMap<>(LlmTask.class), Collectors.toList()));
            List<TaskStats> tasks = new ArrayList<>();
            byTask.forEach((task, tl) -> tasks.add(taskStats(task, tl)));
            LlmTask best = tasks.stream().max(Comparator.comparingDouble(TaskStats::score)).map(TaskStats::task).orElse(null);
            LlmTask weak = tasks.size() < 2 ? null
                    : tasks.stream().min(Comparator.comparingDouble(TaskStats::score)).map(TaskStats::task).orElse(null);
            if (Objects.equals(best, weak)) {
                weak = null;
            }
            Map<LlmStatus, Long> statusCounts = new EnumMap<>(LlmStatus.class);
            list.forEach(c -> statusCounts.merge(c.status(), 1L, Long::sum));
            long matched = list.stream().mapToLong(LlmCallDto::matchedItems).sum();
            long unresolved = list.stream().mapToLong(LlmCallDto::unresolvedItems).sum();
            long totalTokens = list.stream().mapToLong(LlmCallDto::totalTokens).sum();
            result.add(new ModelStats(model, label(model), list.size(),
                    rate(list, c -> c.status() == LlmStatus.SUCCESS),
                    rate(list, c -> c.status() == LlmStatus.FALLBACK),
                    rate(list, c -> c.status().isProviderFailure()),
                    rate(list, c -> c.status() == LlmStatus.LOW_CONFIDENCE),
                    round(list.stream().mapToLong(LlmCallDto::latencyMs).average().orElse(0)),
                    p95(list), matched, unresolved,
                    matched + unresolved == 0 ? 0 : round((double) unresolved / (matched + unresolved)),
                    list.stream().filter(c -> "up".equals(c.feedback())).count(),
                    list.stream().filter(c -> "down".equals(c.feedback())).count(),
                    statusCounts, best, weak, tasks,
                    list.stream().mapToLong(LlmCallDto::inputTokens).sum(),
                    list.stream().mapToLong(LlmCallDto::outputTokens).sum(),
                    totalTokens, round((double) totalTokens / list.size())));
        });
        result.sort(Comparator.comparingLong(ModelStats::calls).reversed().thenComparing(ModelStats::model));
        return result;
    }

    /**
     * Quality score 0-100 for ranking tasks: share of calls that produced an answer,
     * minus penalties for unresolved items and thumbs-down feedback.
     */
    static TaskStats taskStats(LlmTask task, List<LlmCallDto> list) {
        long matched = list.stream().mapToLong(LlmCallDto::matchedItems).sum();
        long unresolved = list.stream().mapToLong(LlmCallDto::unresolvedItems).sum();
        double unresolvedRate = matched + unresolved == 0 ? 0 : (double) unresolved / (matched + unresolved);
        long down = list.stream().filter(c -> "down".equals(c.feedback())).count();
        double answered = rate(list, c -> c.status() == LlmStatus.SUCCESS || c.status() == LlmStatus.FALLBACK);
        double score = 100 * answered - 40 * unresolvedRate - 40 * ((double) down / list.size());
        long tokens = list.stream().mapToLong(LlmCallDto::totalTokens).sum();
        return new TaskStats(task, list.size(), rate(list, c -> c.status() == LlmStatus.SUCCESS),
                rate(list, c -> c.status() == LlmStatus.FALLBACK), rate(list, c -> c.status().isProviderFailure()),
                round(list.stream().mapToLong(LlmCallDto::latencyMs).average().orElse(0)), p95(list),
                round(unresolvedRate), down, round(score), tokens, round((double) tokens / list.size()));
    }

    static MistakeSummary mistakes(List<LlmCallDto> calls) {
        Predicate<LlmCallDto> isMistake = c -> c.status().isProviderFailure() || c.status() == LlmStatus.LOW_CONFIDENCE
                || c.unresolvedItems() > 0 || "down".equals(c.feedback());
        List<LlmCallDto> mistakes = calls.stream().filter(isMistake).toList();
        Map<String, Long> byModel = mistakes.stream()
                .collect(Collectors.groupingBy(LlmCallDto::model, TreeMap::new, Collectors.counting()));
        List<Mistake> recent = new ArrayList<>();
        for (int i = mistakes.size() - 1; i >= 0 && recent.size() < 15; i--) {
            LlmCallDto c = mistakes.get(i);
            recent.add(new Mistake(c.id(), c.timestamp(), c.model(), c.task(), c.status(), c.unresolvedItems(),
                    c.reason(), c.feedback()));
        }
        return new MistakeSummary(calls.stream().filter(c -> c.status().isProviderFailure()).count(),
                calls.stream().filter(c -> c.status() == LlmStatus.LOW_CONFIDENCE).count(),
                calls.stream().filter(c -> c.unresolvedItems() > 0).count(),
                calls.stream().filter(c -> "down".equals(c.feedback())).count(), byModel, recent);
    }

    /** Nearest-rank 95th percentile latency. */
    static long p95(List<LlmCallDto> list) {
        if (list.isEmpty()) {
            return 0;
        }
        long[] sorted = list.stream().mapToLong(LlmCallDto::latencyMs).sorted().toArray();
        int rank = (int) Math.ceil(0.95 * sorted.length);
        return sorted[Math.max(0, rank - 1)];
    }

    private static double rate(List<LlmCallDto> list, Predicate<LlmCallDto> p) {
        return list.isEmpty() ? 0 : round((double) list.stream().filter(p).count() / list.size());
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    public static String label(String model) {
        return BUILT_IN.equals(model) ? "Built-in assistant (Fallback Mode)" : GeminiClient.label(model);
    }
}
