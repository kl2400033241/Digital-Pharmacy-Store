package com.zingzing.pharmacy.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Admin analytics computed in-process with JPA queries: inventory, sales and reconciliation. */
public final class AnalyticsDtos {

    private AnalyticsDtos() {
    }

    // ---------- inventory ----------

    public record CategoryValuation(String category, int skus, long units, BigDecimal valuation) {
    }

    /** A restock suggestion: daysOfCover is null when the medicine has no sales history. */
    public record RestockSuggestion(Long medicineId, String name, String category, int stock, int reorderLevel,
                                    String status, double dailyDemand, Double daysOfCover, int recommendedQty,
                                    boolean prescriptionRequired) {
    }

    public record ForecastModel(int leadTimeDays, int coverDays, int demandWindowDays) {
    }

    public record InventoryReport(int skus, int activeSkus, long units, BigDecimal valuation, int inStock,
                                  int lowStock, int outOfStock, int rxSkus, List<CategoryValuation> byCategory,
                                  List<RestockSuggestion> restockSuggestions, ForecastModel model,
                                  long elapsedMs, Instant generatedAt) {
    }

    // ---------- sales ----------

    public record Bucket(String key, long orders, BigDecimal amount) {
    }

    public record TopSeller(Long medicineId, String name, long units, BigDecimal revenue, long orders) {
    }

    public record Fulfilment(String milestone, long orders, double avgHours, double minHours, double maxHours) {
    }

    public record SalesReport(long orders, BigDecimal revenue, BigDecimal averageOrderValue, long ordersLast30Days,
                              BigDecimal revenueLast30Days, List<Bucket> byStatus, List<Bucket> byPaymentStatus,
                              List<Bucket> byPaymentMethod, List<TopSeller> topSellers,
                              List<Fulfilment> fulfilmentHours, long elapsedMs, Instant generatedAt) {
    }

    // ---------- reconciliation ----------

    public record Issue(String check, String ref, String detail) {
    }

    public record Commitment(Long medicineId, String name, long openOrderUnits, int stock) {
    }

    public record ReconciliationReport(Map<String, Long> checked, int issueCount, Map<String, Long> issuesByCheck,
                                       List<Issue> issues, boolean consistent, List<Commitment> openOrderCommitments,
                                       long elapsedMs, Instant generatedAt) {
    }
}
