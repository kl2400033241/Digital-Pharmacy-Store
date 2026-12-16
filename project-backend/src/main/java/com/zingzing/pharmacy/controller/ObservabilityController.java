package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.ObservabilityDtos.*;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.observability.AlertService;
import com.zingzing.pharmacy.observability.LlmStatus;
import com.zingzing.pharmacy.observability.LlmTask;
import com.zingzing.pharmacy.observability.LlmTelemetryService;
import com.zingzing.pharmacy.observability.ObservabilityService;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;

/** Admin observability: LLM telemetry, model comparison, mistakes and alerts. */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class ObservabilityController {

    private final ObservabilityService observability;
    private final LlmTelemetryService telemetry;
    private final AlertService alerts;

    public ObservabilityController(ObservabilityService observability, LlmTelemetryService telemetry, AlertService alerts) {
        this.observability = observability;
        this.telemetry = telemetry;
        this.alerts = alerts;
    }

    @GetMapping("/observability")
    public ObservabilityDashboard dashboard(@RequestParam(required = false) String model,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String task,
                                            @RequestParam(defaultValue = "50") int limit) {
        return observability.dashboard(model, status(status), task(task), limit);
    }

    @GetMapping("/observability/calls")
    public List<LlmCallDto> calls(@RequestParam(required = false) String model,
                                  @RequestParam(required = false) String status,
                                  @RequestParam(required = false) String task,
                                  @RequestParam(defaultValue = "50") int limit) {
        return telemetry.recent(model, status(status), task(task), limit);
    }

    @GetMapping("/observability/models")
    public List<ModelStats> models() {
        return telemetry.modelStats();
    }

    @GetMapping("/alerts")
    public List<AlertDto> alerts(@RequestParam(defaultValue = "false") boolean all) {
        return all ? alerts.all() : alerts.active();
    }

    @PostMapping("/alerts/{id}/acknowledge")
    public AlertDto acknowledge(@PathVariable String id, @AuthenticationPrincipal AppUserPrincipal principal) {
        return alerts.acknowledge(id, principal.getUsername());
    }

    private static LlmStatus status(String value) {
        if (value == null || value.isBlank() || value.equalsIgnoreCase("all")) {
            return null;
        }
        try {
            return LlmStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Unknown status filter: " + value);
        }
    }

    private static LlmTask task(String value) {
        if (value == null || value.isBlank() || value.equalsIgnoreCase("all")) {
            return null;
        }
        try {
            return LlmTask.parse(value);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Unknown task filter: " + value);
        }
    }
}
