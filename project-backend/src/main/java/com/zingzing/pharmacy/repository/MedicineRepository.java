package com.zingzing.pharmacy.repository;

import com.zingzing.pharmacy.model.Medicine;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface MedicineRepository extends JpaRepository<Medicine, Long>, JpaSpecificationExecutor<Medicine> {

    /**
     * Locks the rows for the duration of the order transaction so two concurrent
     * checkouts cannot both spend the same stock. Ordered by id to keep lock
     * acquisition consistent and avoid deadlocks.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Medicine m where m.id in :ids order by m.id")
    List<Medicine> findAllByIdForUpdate(@Param("ids") Collection<Long> ids);

    @Query("select distinct m.category from Medicine m where m.active = true order by m.category")
    List<String> findActiveCategories();

    @Query("select count(m) from Medicine m where m.active = true and m.stockQuantity <= m.reorderLevel")
    long countLowStock();
}
