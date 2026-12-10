package com.zingzing.pharmacy.repository;

import com.zingzing.pharmacy.model.Order;
import com.zingzing.pharmacy.model.OrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, Long> {

    List<Order> findByUserIdOrderByPlacedAtDesc(Long userId);

    List<Order> findAllByOrderByPlacedAtDesc();

    Optional<Order> findByTrackingNumberIgnoreCase(String trackingNumber);

    boolean existsByTrackingNumber(String trackingNumber);

    long countByUserId(Long userId);

    long countByStatus(OrderStatus status);

    @Query("select coalesce(sum(o.totalAmount), 0) from Order o where o.user.id = :userId")
    BigDecimal sumTotalByUserId(@Param("userId") Long userId);

    @Query("select coalesce(sum(o.totalAmount), 0) from Order o")
    BigDecimal sumTotal();
}
