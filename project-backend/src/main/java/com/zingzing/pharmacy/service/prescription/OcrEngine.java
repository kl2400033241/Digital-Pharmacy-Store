package com.zingzing.pharmacy.service.prescription;

import java.util.List;

/** Local text extraction used in Fallback Mode. Implementations must never throw for unreadable input. */
public interface OcrEngine {

    /** available=false means no OCR binary is installed; error is a short, non-sensitive explanation. */
    record OcrResult(boolean available, List<String> lines, String engine, String error) {
    }

    OcrResult extract(byte[] image, String mimeType);
}
