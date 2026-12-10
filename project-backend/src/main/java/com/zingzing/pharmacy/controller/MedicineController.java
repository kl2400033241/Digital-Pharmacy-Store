package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;
import com.zingzing.pharmacy.dto.MedicineDtos.MedicineRequest;
import com.zingzing.pharmacy.dto.MedicineDtos.StockUpdateRequest;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.MedicineService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/medicines")
public class MedicineController {

    private final MedicineService medicineService;

    public MedicineController(MedicineService medicineService) {
        this.medicineService = medicineService;
    }

    /** Public catalog search. Inactive items are only included for admins who ask for them. */
    @GetMapping
    public List<MedicineDto> list(@RequestParam(required = false) String search,
                                  @RequestParam(required = false) String category,
                                  @RequestParam(defaultValue = "false") boolean inStock,
                                  @RequestParam(defaultValue = "false") boolean includeInactive,
                                  @AuthenticationPrincipal AppUserPrincipal principal) {
        boolean admin = principal != null && principal.isAdmin();
        return medicineService.search(search, category, inStock, includeInactive && admin);
    }

    @GetMapping("/categories")
    public List<String> categories() {
        return medicineService.categories();
    }

    @GetMapping("/{id}")
    public MedicineDto get(@PathVariable Long id, @AuthenticationPrincipal AppUserPrincipal principal) {
        return medicineService.get(id, principal != null && principal.isAdmin());
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public MedicineDto create(@Valid @RequestBody MedicineRequest request) {
        return medicineService.create(request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public MedicineDto update(@PathVariable Long id, @Valid @RequestBody MedicineRequest request) {
        return medicineService.update(id, request);
    }

    @PatchMapping("/{id}/stock")
    @PreAuthorize("hasRole('ADMIN')")
    public MedicineDto updateStock(@PathVariable Long id, @Valid @RequestBody StockUpdateRequest request) {
        return medicineService.updateStock(id, request);
    }
}
