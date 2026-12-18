package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import com.zingzing.pharmacy.dto.ObservabilityDtos.TelemetrySummary;
import com.zingzing.pharmacy.model.LlmCallLog;
import com.zingzing.pharmacy.repository.LlmCallLogRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Database trouble must never break a chat reply or a scan: writes and reads degrade to memory. */
class LlmCallLogStoreTest {

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final LlmCallLogRepository repository = mock(LlmCallLogRepository.class);
    private final LlmCallLogStore store = new LlmCallLogStore(repository, meters);

    @AfterEach
    void tearDown() {
        store.shutdown();
    }

    private LlmTelemetryService telemetry() {
        AppProperties props = new AppProperties(null, null, null, null, null,
                new AppProperties.Alerts("", 300, 10, 0.3, 3, 5000));
        return new LlmTelemetryService(meters, new AlertService(props, meters, new ObjectMapper()),
                new ObjectMapper().findAndRegisterModules(), store, LangfuseTracer.disabled());
    }

    @Test
    @SuppressWarnings("unchecked")
    void failingDatabaseDoesNotBreakRecordingOrReads() {
        when(repository.save(any())).thenThrow(new DataAccessResourceFailureException("connection refused"));
        when(repository.findAll(any(Specification.class), any(Pageable.class)))
                .thenThrow(new DataAccessResourceFailureException("connection refused"));
        when(repository.tokenAggregate()).thenThrow(new DataAccessResourceFailureException("connection refused"));
        when(repository.findById(any())).thenThrow(new DataAccessResourceFailureException("connection refused"));
        LlmTelemetryService telemetry = telemetry();

        LlmCallDto call = telemetry.record("gemini-3.5-flash-lite", LlmTask.GENERAL_CHAT, 50, LlmStatus.SUCCESS, 0, 0,
                null, new TokenUsage(30, 10, 40));
        assertThat(store.flush(Duration.ofSeconds(5))).isTrue();

        // Served from the in-memory window instead.
        assertThat(telemetry.recent(null, null, null, 10)).extracting(LlmCallDto::id).containsExactly(call.id());
        TelemetrySummary summary = telemetry.summary();
        assertThat(summary.persistent()).isFalse();
        assertThat(summary.tokens().persisted()).isFalse();
        assertThat(summary.tokens().totalTokens()).isEqualTo(40);
        assertThat(telemetry.feedback(call.id(), "up", null, "USER").feedback()).isEqualTo("up");
        assertThat(meters.find("pharmacy.llm.persist.failures").tag("stage", "write").counter().count()).isEqualTo(1);
        assertThat(meters.find("pharmacy.llm.persist.failures").tag("stage", "read").counter().count()).isPositive();
    }

    @Test
    void slowDatabaseNeverBlocksTheCaller() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(repository.save(any())).thenAnswer(inv -> {
            release.await(10, TimeUnit.SECONDS);
            return inv.getArgument(0);
        });
        LlmTelemetryService telemetry = telemetry();

        long t0 = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            telemetry.record(LlmTelemetryService.BUILT_IN, LlmTask.SEARCH, 1, LlmStatus.SUCCESS, 1, 0, null);
        }
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isLessThan(2_000);
        release.countDown();
        assertThat(store.flush(Duration.ofSeconds(10))).isTrue();
        verify(repository, times(20)).save(any());
    }

    @Test
    void fullQueueDropsRowsInsteadOfFailing() {
        CountDownLatch release = new CountDownLatch(1);
        when(repository.save(any())).thenAnswer(inv -> {
            release.await(10, TimeUnit.SECONDS);
            return inv.getArgument(0);
        });
        LlmCallDto c = new LlmCallDto("x", Instant.now(), null, "m", LlmTask.SEARCH, 1, LlmStatus.SUCCESS, 0, 0, null, null);
        assertThatCode(() -> {
            for (int i = 0; i < LlmCallLogStore.QUEUE_CAPACITY + 10; i++) {
                store.save(c);
            }
        }).doesNotThrowAnyException();
        assertThat(meters.find("pharmacy.llm.persist.failures").tag("stage", "queue_full").counter().count()).isPositive();
        release.countDown();
    }

    @Test
    void rowsAreScrubbedAgainBeforeTheyAreWritten() {
        // Even a DTO that skipped the telemetry scrubber cannot put secrets in the table.
        LlmCallDto raw = new LlmCallDto("id-1", Instant.now(), "Bearer abcdefghijklmnop", "gemini-3.5-flash-lite",
                LlmTask.PRESCRIPTION_SCAN, 10, LlmStatus.AUTH_ERROR, 0, 0,
                "api_key=" + "AI" + "zaSyA1234567890abcdefghijklmnopqrstu password: s3cr3tpass mail bob@example.org",
                null, 0, 0, 0, null);
        LlmCallLog row = LlmCallLogStore.toEntity(raw);
        assertThat(row.getReason()).doesNotContain("zaSyA1234567890").doesNotContain("s3cr3tpass")
                .doesNotContain("bob@example.org");
        assertThat(row.getRequestId()).doesNotContain("abcdefghijklmnop");

        LlmCallDto back = LlmCallLogStore.toDto(row);
        assertThat(back.task()).isEqualTo(LlmTask.PRESCRIPTION_SCAN);
        assertThat(back.status()).isEqualTo(LlmStatus.AUTH_ERROR);
        assertThat(back.totalTokens()).isZero();
    }
}
