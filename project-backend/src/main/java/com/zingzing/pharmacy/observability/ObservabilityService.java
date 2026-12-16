package com.zingzing.pharmacy.observability;

import com.zingzing.pharmacy.dto.ObservabilityDtos.*;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.boot.actuate.health.HealthComponent;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.time.Instant;

/** Admin observability dashboard: health, Micrometer counters, alert thresholds and LLM telemetry. */
@Service
public class ObservabilityService {

    private final LlmTelemetryService telemetry;
    private final AlertService alerts;
    private final MeterRegistry meters;
    private final HealthEndpoint health;

    public ObservabilityService(LlmTelemetryService telemetry, AlertService alerts, MeterRegistry meters,
                                HealthEndpoint health) {
        this.telemetry = telemetry;
        this.alerts = alerts;
        this.meters = meters;
        this.health = health;
    }

    public ObservabilityDashboard dashboard(String model, LlmStatus status, LlmTask task, int limit) {
        return new ObservabilityDashboard(health(), counters(), alerts.thresholds(), telemetry.summary(),
                telemetry.recent(model, status, task, limit));
    }

    public Health health() {
        String overall;
        String db = "UNKNOWN";
        try {
            HealthComponent h = health.health();
            overall = h.getStatus().getCode();
            HealthComponent dbHealth = health.healthForPath("db");
            if (dbHealth != null) {
                db = dbHealth.getStatus().getCode();
            }
        } catch (RuntimeException e) {
            overall = "UNKNOWN";
        }
        return new Health(overall, Instant.now(), ManagementFactory.getRuntimeMXBean().getUptime() / 1000, db);
    }

    public Counters counters() {
        double llm = meters.find("pharmacy.llm.calls").timers().stream().mapToDouble(Timer::count).sum();
        return new Counters(llm, sum("pharmacy.alerts.triggered"), sum("pharmacy.prescription.scans"),
                sum("pharmacy.orders.created"), sum("pharmacy.http.requests"));
    }

    private double sum(String name) {
        return meters.find(name).counters().stream().mapToDouble(Counter::count).sum();
    }
}
