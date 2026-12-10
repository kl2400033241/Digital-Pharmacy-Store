package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.AdminUserDtos.UpdateUserRequest;
import com.zingzing.pharmacy.dto.AdminUserDtos.UserDetailDto;
import com.zingzing.pharmacy.dto.OrderDtos.DashboardDto;
import com.zingzing.pharmacy.dto.UserDto;
import com.zingzing.pharmacy.repository.MedicineRepository;
import com.zingzing.pharmacy.repository.UserRepository;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.AdminUserService;
import com.zingzing.pharmacy.service.OrderService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    private final AdminUserService adminUserService;
    private final OrderService orderService;
    private final MedicineRepository medicineRepository;
    private final UserRepository userRepository;

    public AdminController(AdminUserService adminUserService, OrderService orderService,
                           MedicineRepository medicineRepository, UserRepository userRepository) {
        this.adminUserService = adminUserService;
        this.orderService = orderService;
        this.medicineRepository = medicineRepository;
        this.userRepository = userRepository;
    }

    @GetMapping("/dashboard")
    public DashboardDto dashboard() {
        return orderService.dashboard(medicineRepository.count(), medicineRepository.countLowStock(),
                userRepository.count());
    }

    @GetMapping("/users")
    public List<UserDto> users() {
        return adminUserService.list();
    }

    @GetMapping("/users/{id}")
    public UserDetailDto user(@PathVariable Long id) {
        return adminUserService.detail(id);
    }

    @PatchMapping("/users/{id}")
    public UserDto updateUser(@PathVariable Long id, @RequestBody UpdateUserRequest request,
                              @AuthenticationPrincipal AppUserPrincipal principal) {
        return adminUserService.update(id, request, principal.getId());
    }
}
