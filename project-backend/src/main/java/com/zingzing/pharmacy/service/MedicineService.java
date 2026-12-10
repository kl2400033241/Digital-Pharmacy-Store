package com.zingzing.pharmacy.service;

import com.zingzing.pharmacy.dto.MedicineDtos.MedicineDto;
import com.zingzing.pharmacy.dto.MedicineDtos.MedicineRequest;
import com.zingzing.pharmacy.dto.MedicineDtos.StockMode;
import com.zingzing.pharmacy.dto.MedicineDtos.StockUpdateRequest;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.model.Medicine;
import com.zingzing.pharmacy.repository.MedicineRepository;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;

@Service
public class MedicineService {

    private final MedicineRepository medicineRepository;

    public MedicineService(MedicineRepository medicineRepository) {
        this.medicineRepository = medicineRepository;
    }

    @Transactional(readOnly = true)
    public List<MedicineDto> search(String search, String category, boolean inStockOnly, boolean includeInactive) {
        Specification<Medicine> spec = (root, query, cb) -> cb.conjunction();
        if (!includeInactive) {
            spec = spec.and((root, query, cb) -> cb.isTrue(root.get("active")));
        }
        if (category != null && !category.isBlank() && !"all".equalsIgnoreCase(category)) {
            String c = category.trim().toLowerCase(Locale.ROOT);
            spec = spec.and((root, query, cb) -> cb.equal(cb.lower(root.get("category")), c));
        }
        if (search != null && !search.isBlank()) {
            String like = "%" + search.trim().toLowerCase(Locale.ROOT)
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            spec = spec.and((root, query, cb) -> cb.or(
                    cb.like(cb.lower(root.get("name")), like, '\\'),
                    cb.like(cb.lower(cb.coalesce(root.get("genericName"), "")), like, '\\'),
                    cb.like(cb.lower(cb.coalesce(root.get("manufacturer"), "")), like, '\\'),
                    cb.like(cb.lower(root.get("category")), like, '\\')));
        }
        if (inStockOnly) {
            spec = spec.and((root, query, cb) -> cb.greaterThan(root.get("stockQuantity"), 0));
        }
        return medicineRepository.findAll(spec, Sort.by("name").ascending()).stream().map(MedicineDto::from).toList();
    }

    @Transactional(readOnly = true)
    public List<String> categories() {
        return medicineRepository.findActiveCategories();
    }

    @Transactional(readOnly = true)
    public MedicineDto get(Long id, boolean includeInactive) {
        Medicine m = find(id);
        if (!m.isActive() && !includeInactive) {
            throw ApiException.notFound("Medicine not found");
        }
        return MedicineDto.from(m);
    }

    @Transactional
    public MedicineDto create(MedicineRequest request) {
        Medicine m = new Medicine();
        apply(m, request);
        return MedicineDto.from(medicineRepository.save(m));
    }

    @Transactional
    public MedicineDto update(Long id, MedicineRequest request) {
        Medicine m = find(id);
        apply(m, request);
        return MedicineDto.from(medicineRepository.saveAndFlush(m));
    }

    @Transactional
    public MedicineDto updateStock(Long id, StockUpdateRequest request) {
        Medicine m = medicineRepository.findAllByIdForUpdate(List.of(id)).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Medicine not found"));
        StockMode mode = request.mode() == null ? StockMode.SET : request.mode();
        long next = switch (mode) {
            case SET -> request.quantity();
            case ADD -> (long) m.getStockQuantity() + request.quantity();
            case REMOVE -> (long) m.getStockQuantity() - request.quantity();
        };
        if (next < 0) {
            throw ApiException.badRequest("Cannot remove " + request.quantity() + " units: only "
                    + m.getStockQuantity() + " in stock.");
        }
        if (next > 1_000_000) {
            throw ApiException.badRequest("Resulting stock exceeds the allowed maximum of 1,000,000 units.");
        }
        m.setStockQuantity((int) next);
        return MedicineDto.from(medicineRepository.saveAndFlush(m));
    }

    private Medicine find(Long id) {
        return medicineRepository.findById(id).orElseThrow(() -> ApiException.notFound("Medicine not found"));
    }

    private static void apply(Medicine m, MedicineRequest r) {
        m.setName(r.name().trim());
        m.setGenericName(trimToNull(r.genericName()));
        m.setManufacturer(trimToNull(r.manufacturer()));
        m.setCategory(r.category().trim());
        m.setDosageForm(trimToNull(r.dosageForm()));
        m.setStrength(trimToNull(r.strength()));
        m.setDescription(trimToNull(r.description()));
        m.setPrice(r.price().setScale(2, RoundingMode.HALF_UP));
        m.setStockQuantity(r.stockQuantity());
        if (r.reorderLevel() != null) {
            m.setReorderLevel(r.reorderLevel());
        }
        if (r.prescriptionRequired() != null) {
            m.setPrescriptionRequired(r.prescriptionRequired());
        }
        if (r.active() != null) {
            m.setActive(r.active());
        }
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
