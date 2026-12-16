package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.AnalyticsDtos.InventoryReport;
import com.zingzing.pharmacy.dto.AnalyticsDtos.ReconciliationReport;
import com.zingzing.pharmacy.dto.AnalyticsDtos.SalesReport;
import com.zingzing.pharmacy.service.analytics.PharmacyAnalyticsService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin analytics computed in-process: inventory valuation and restock, sales, reconciliation. */
@RestController
@RequestMapping("/api/admin/analytics")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsController {

    private final PharmacyAnalyticsService analytics;

    public AnalyticsController(PharmacyAnalyticsService analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/inventory")
    public InventoryReport inventory() {
        return analytics.inventory();
    }

    @GetMapping("/sales")
    public SalesReport sales() {
        return analytics.sales();
    }

    @GetMapping("/reconciliation")
    public ReconciliationReport reconciliation() {
        return analytics.reconcile();
    }
}
