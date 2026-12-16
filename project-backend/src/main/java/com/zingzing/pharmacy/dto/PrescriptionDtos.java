package com.zingzing.pharmacy.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.zingzing.pharmacy.dto.AssistantDtos.Notice;
import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;

import java.time.Instant;
import java.util.List;

public final class PrescriptionDtos {

    private PrescriptionDtos() {
    }

    /** What happened to one prescription line. ADDED and PARTIAL lines go into the cart. */
    public enum ItemStatus { ADDED, PARTIAL, OUT_OF_STOCK, AMBIGUOUS, UNRECOGNIZED }

    /**
     * One recognized prescription line. quantity is the number of packs to add (the
     * parsed amount, capped by stock for PARTIAL); requestedQuantity is what was read.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ScanItem(String line, String name, String strength, int requestedQuantity, int quantity,
                           String dosage, String duration, Double confidence, ItemStatus status, String reason,
                           MedicineDto medicine, List<String> suggestions) {
    }

    /**
     * Result of a scan. engine: GEMINI_VISION or LOCAL_OCR. prescriptionReference links
     * the scan to the user's cart so Rx medicines can be checked at checkout.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ScanResponse(String prescriptionReference, Instant referenceExpiresAt, String engine, String model,
                               List<ScanItem> items, int addedCount, int reviewCount, boolean prescriptionRequired,
                               String doctor, String date, String notes, List<Notice> notices, String telemetryId,
                               long elapsedMs) {
    }
}
