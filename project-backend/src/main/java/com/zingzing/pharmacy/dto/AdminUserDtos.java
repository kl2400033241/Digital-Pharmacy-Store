package com.zingzing.pharmacy.dto;

import com.zingzing.pharmacy.model.Role;

import java.math.BigDecimal;
import java.util.List;

public final class AdminUserDtos {

    private AdminUserDtos() {
    }

    /** Partial update: null fields are left unchanged. */
    public record UpdateUserRequest(Role role, Boolean enabled) {
    }

    public record UserDetailDto(UserDto user, long orderCount, BigDecimal totalSpent, List<OrderSummaryDto> recentOrders) {
    }
}
