package com.zingzing.pharmacy.service;

import com.zingzing.pharmacy.dto.AdminUserDtos.UpdateUserRequest;
import com.zingzing.pharmacy.dto.AdminUserDtos.UserDetailDto;
import com.zingzing.pharmacy.dto.OrderSummaryDto;
import com.zingzing.pharmacy.dto.UserDto;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.model.Role;
import com.zingzing.pharmacy.model.User;
import com.zingzing.pharmacy.repository.OrderRepository;
import com.zingzing.pharmacy.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class AdminUserService {

    private final UserRepository userRepository;
    private final OrderRepository orderRepository;

    public AdminUserService(UserRepository userRepository, OrderRepository orderRepository) {
        this.userRepository = userRepository;
        this.orderRepository = orderRepository;
    }

    @Transactional(readOnly = true)
    public List<UserDto> list() {
        return userRepository.findAllByOrderByCreatedAtAsc().stream().map(UserDto::from).toList();
    }

    @Transactional(readOnly = true)
    public UserDetailDto detail(Long id) {
        User user = find(id);
        List<OrderSummaryDto> recent = orderRepository.findByUserIdOrderByPlacedAtDesc(id).stream()
                .limit(10).map(OrderSummaryDto::from).toList();
        return new UserDetailDto(UserDto.from(user), orderRepository.countByUserId(id),
                orderRepository.sumTotalByUserId(id), recent);
    }

    /**
     * Updates role and/or account status with guard rails: admins cannot lock
     * themselves out, and the last active admin can never be demoted or suspended.
     */
    @Transactional
    public UserDto update(Long id, UpdateUserRequest request, Long actingAdminId) {
        if (request.role() == null && request.enabled() == null) {
            throw ApiException.badRequest("Provide a role or an account status to change.");
        }
        User user = find(id);
        boolean demoting = request.role() != null && user.getRole() == Role.ADMIN && request.role() != Role.ADMIN;
        boolean disabling = Boolean.FALSE.equals(request.enabled()) && user.isEnabled();

        if (user.getId().equals(actingAdminId) && (demoting || disabling)) {
            throw ApiException.badRequest("You cannot remove your own admin access or suspend your own account.");
        }
        if (user.getRole() == Role.ADMIN && user.isEnabled() && (demoting || disabling)
                && userRepository.countByRoleAndEnabledTrue(Role.ADMIN) <= 1) {
            throw ApiException.conflict("At least one active admin account must remain.");
        }
        if (request.role() != null) {
            user.setRole(request.role());
        }
        if (request.enabled() != null) {
            user.setEnabled(request.enabled());
        }
        return UserDto.from(user);
    }

    private User find(Long id) {
        return userRepository.findById(id).orElseThrow(() -> ApiException.notFound("User not found"));
    }
}
