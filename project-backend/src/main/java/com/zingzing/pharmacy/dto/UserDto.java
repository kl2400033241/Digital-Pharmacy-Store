package com.zingzing.pharmacy.dto;

import com.zingzing.pharmacy.model.Role;
import com.zingzing.pharmacy.model.User;

import java.time.Instant;

public record UserDto(Long id, String fullName, String email, String phone, String address, Role role,
                      boolean enabled, Instant createdAt, Instant lastLoginAt) {

    public static UserDto from(User u) {
        return new UserDto(u.getId(), u.getFullName(), u.getEmail(), u.getPhone(), u.getAddress(), u.getRole(),
                u.isEnabled(), u.getCreatedAt(), u.getLastLoginAt());
    }
}
