package com.zingzing.pharmacy.observability;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/** What an assistant or scan invocation was asked to do. */
public enum LlmTask {
    ORDER_PREVIEW, SEARCH, PRESCRIPTION_SCAN, ADMIN_ANALYTICS, GENERAL_CHAT;

    @JsonValue
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    @JsonCreator
    public static LlmTask parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return LlmTask.valueOf(value.trim().toUpperCase(Locale.ROOT));
    }

    /** Task for an assistant tool name; tracking and help count as general chat. */
    public static LlmTask forTool(String tool) {
        if (tool == null) {
            return GENERAL_CHAT;
        }
        return switch (tool) {
            case "preview_order", "reorder_last_order" -> ORDER_PREVIEW;
            case "search_medicines" -> SEARCH;
            case "inventory_audit", "sales_analytics", "stock_reconciliation", "llm_insights" -> ADMIN_ANALYTICS;
            default -> GENERAL_CHAT;
        };
    }
}
