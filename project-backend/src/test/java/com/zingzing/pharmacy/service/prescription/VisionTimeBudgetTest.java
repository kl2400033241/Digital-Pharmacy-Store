package com.zingzing.pharmacy.service.prescription;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zingzing.pharmacy.config.AppProperties;
import com.zingzing.pharmacy.dto.ObservabilityDtos.LlmCallDto;
import com.zingzing.pharmacy.dto.PrescriptionDtos.ScanResponse;
import com.zingzing.pharmacy.model.Role;
import com.zingzing.pharmacy.model.User;
import com.zingzing.pharmacy.observability.LlmStatus;
import com.zingzing.pharmacy.observability.LlmTask;
import com.zingzing.pharmacy.observability.LlmTelemetryService;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.assistant.GeminiClient;
import com.zingzing.pharmacy.service.assistant.GeminiClient.GeminiException;
import com.zingzing.pharmacy.service.assistant.GeminiKeyResolver;
import com.zingzing.pharmacy.service.assistant.MedicineMatcher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The scan's vision time budget and the "one more model after a timeout" rule, with a mocked
 * Gemini client whose calls take a controlled amount of time.
 */
class VisionTimeBudgetTest {

    private static final byte[] PNG = Arrays.copyOf(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}, 64);

    private GeminiClient gemini;
    private LlmTelemetryService telemetry;
    private final List<LlmStatus> recorded = new ArrayList<>();
    private final List<String> reasons = new ArrayList<>();

    @BeforeEach
    void setUp() {
        gemini = mock(GeminiClient.class);
        telemetry = mock(LlmTelemetryService.class);
        when(telemetry.record(anyString(), any(LlmTask.class), anyLong(), any(LlmStatus.class), anyInt(), anyInt(), any(), any()))
                .thenAnswer(inv -> {
                    recorded.add(inv.getArgument(3));
                    reasons.add(inv.getArgument(6));
                    return new LlmCallDto(UUID.randomUUID().toString(), Instant.now(), null, inv.getArgument(0),
                            inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), inv.getArgument(4),
                            inv.getArgument(5), inv.getArgument(6), null);
                });
    }

    private PrescriptionScanService service(int visionTimeoutSeconds, int budgetSeconds) {
        when(gemini.visionTimeout()).thenReturn(Duration.ofSeconds(visionTimeoutSeconds));
        GeminiKeyResolver keys = mock(GeminiKeyResolver.class);
        when(keys.activeKey(anyLong())).thenReturn("AIzaUnitTestKey");
        when(keys.preferredModel(anyLong())).thenReturn(GeminiClient.MODELS.get(0));
        OcrEngine ocr = mock(OcrEngine.class);
        when(ocr.extract(any(), any())).thenReturn(new OcrEngine.OcrResult(true, List.of(), "test", null));
        AppProperties props = new AppProperties(null, null,
                new AppProperties.Assistant("", null, null, 20, 0, 60, visionTimeoutSeconds, budgetSeconds),
                new AppProperties.Prescriptions(8L * 1024 * 1024, 24, "none", 5), null, null);
        return new PrescriptionScanService(gemini, keys, ocr, mock(MedicineMatcher.class), new PrescriptionStore(props),
                telemetry, new SimpleMeterRegistry(), new ObjectMapper(), props);
    }

    private static AppUserPrincipal customer() {
        User u = new User();
        u.setId(7L);
        u.setEmail("budget@example.com");
        u.setRole(Role.USER);
        return new AppUserPrincipal(u);
    }

    private ScanResponse scan(PrescriptionScanService s) {
        return s.scan(new MockMultipartFile("file", "rx.png", "image/png", PNG), customer());
    }

    /** Each call waits until its limit (or delay, if shorter) and then fails the way Google would. */
    private void calls(Duration delay, boolean timeOut) {
        when(gemini.extractFromImage(anyString(), anyString(), anyString(), any(), anyString(), any(), any(Duration.class)))
                .thenAnswer(inv -> {
                    Duration limit = inv.getArgument(6);
                    Duration wait = timeOut ? limit : delay;
                    Thread.sleep(wait.toMillis());
                    if (timeOut) {
                        throw new GeminiException(0, "Timed out after " + limit.toSeconds() + " s", null,
                                GeminiClient.REASON_TIMEOUT);
                    }
                    throw new GeminiException(503, "The model is overloaded", null);
                });
    }

    private boolean notice(ScanResponse r, String code) {
        return r.notices().stream().anyMatch(n -> n.code().equals(code));
    }

    @Test
    void afterATimeoutOnlyOneMoreModelIsTried() {
        PrescriptionScanService s = service(1, 30);           // plenty of budget for all three models
        calls(null, true);
        long t0 = System.nanoTime();
        ScanResponse r = scan(s);
        long ms = (System.nanoTime() - t0) / 1_000_000;

        verify(gemini, times(2)).extractFromImage(anyString(), anyString(), anyString(), any(), anyString(), any(), any(Duration.class));
        assertThat(ms).isLessThan(2_900);                      // two 1 s waits, not three
        assertThat(recorded).containsExactly(LlmStatus.TIMEOUT, LlmStatus.TIMEOUT, LlmStatus.FALLBACK);
        assertThat(recorded).doesNotContain(LlmStatus.PARSE_ERROR);
        assertThat(reasons.get(0)).startsWith("Timed out after");
        assertThat(reasons.get(2)).contains("VISION_TIMEOUT");
        assertThat(r.engine()).isEqualTo("LOCAL_OCR");
        assertThat(notice(r, "VISION_TIMEOUT")).isTrue();
        assertThat(notice(r, "VISION_UNAVAILABLE")).isFalse();
        assertThat(r.notices().stream().filter(n -> n.code().equals("VISION_TIMEOUT")).findFirst().orElseThrow().message())
                .contains("timed out").doesNotContain("busy");
    }

    @Test
    void theBudgetCapsAllAttemptsAndShortensTheLastOne() {
        PrescriptionScanService s = service(5, 3);            // each call may take 5 s, the scan only 3 s
        calls(null, true);
        ArgumentCaptor<Duration> limits = ArgumentCaptor.forClass(Duration.class);
        long t0 = System.nanoTime();
        ScanResponse r = scan(s);
        long ms = (System.nanoTime() - t0) / 1_000_000;

        verify(gemini, times(1)).extractFromImage(anyString(), anyString(), anyString(), any(), anyString(), any(), limits.capture());
        assertThat(limits.getValue()).isLessThanOrEqualTo(Duration.ofSeconds(3));   // the budget, not the 5 s limit
        assertThat(ms).isLessThan(4_000);
        assertThat(notice(r, "VISION_TIMEOUT")).isTrue();
    }

    @Test
    void slowFailuresStopWhenTheBudgetIsSpentEvenWithoutATimeout() {
        PrescriptionScanService s = service(2, 3);            // a model is only started with >= 2 s left
        calls(Duration.ofMillis(1_300), false);              // 503 after 1.3 s: 1.7 s left, too little for another
        ScanResponse r = scan(s);

        verify(gemini, times(1)).extractFromImage(anyString(), anyString(), anyString(), any(), anyString(), any(), any(Duration.class));
        assertThat(recorded.get(0)).isEqualTo(LlmStatus.RATE_LIMITED);
        assertThat(notice(r, "VISION_TIMEOUT")).isTrue();
    }

    @Test
    void quickFailuresStillTryEveryModelAndSayWhy() {
        PrescriptionScanService s = service(5, 30);
        calls(Duration.ZERO, false);                          // instant 503 from every model
        ScanResponse r = scan(s);

        verify(gemini, times(GeminiClient.MODELS.size()))
                .extractFromImage(anyString(), anyString(), anyString(), any(), anyString(), any(), any(Duration.class));
        assertThat(notice(r, "VISION_UNAVAILABLE")).isTrue();
        assertThat(notice(r, "VISION_TIMEOUT")).isFalse();
        assertThat(r.notices().stream().filter(n -> n.code().equals("VISION_UNAVAILABLE")).findFirst().orElseThrow().message())
                .contains("rate limited");
    }

    @Test
    void networkAndTimeoutFailuresAreClassifiedForTelemetry() {
        assertThat(new GeminiException(0, "Timed out", null, GeminiClient.REASON_TIMEOUT).telemetryStatus())
                .isEqualTo(LlmStatus.TIMEOUT);
        assertThat(new GeminiException(504, "Deadline exceeded", null).telemetryStatus()).isEqualTo(LlmStatus.TIMEOUT);
        assertThat(new GeminiException(0, "Network error: ConnectException", null, GeminiClient.REASON_NETWORK)
                .telemetryStatus()).isEqualTo(LlmStatus.NETWORK_ERROR);
        assertThat(new GeminiException(422, "bad JSON", null, "PARSE_ERROR").telemetryStatus()).isEqualTo(LlmStatus.PARSE_ERROR);
        assertThat(new GeminiException(429, "quota", null).telemetryStatus()).isEqualTo(LlmStatus.RATE_LIMITED);
        assertThat(LlmStatus.TIMEOUT.isProviderFailure()).isTrue();
        assertThat(LlmStatus.NETWORK_ERROR.isProviderFailure()).isTrue();
    }
}
