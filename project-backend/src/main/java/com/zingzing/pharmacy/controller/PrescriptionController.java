package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.PrescriptionDtos.ScanResponse;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.prescription.PrescriptionScanService;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Prescription upload: JPG, PNG or WEBP up to 8 MB, signed-in customers only. */
@RestController
@RequestMapping("/api/prescriptions")
public class PrescriptionController {

    private final PrescriptionScanService scanService;

    public PrescriptionController(PrescriptionScanService scanService) {
        this.scanService = scanService;
    }

    @PostMapping(path = "/scan", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ScanResponse scan(@RequestPart("file") MultipartFile file, @AuthenticationPrincipal AppUserPrincipal principal) {
        return scanService.scan(file, principal);
    }
}
