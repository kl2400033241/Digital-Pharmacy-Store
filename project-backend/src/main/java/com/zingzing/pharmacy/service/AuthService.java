package com.zingzing.pharmacy.service;

import com.zingzing.pharmacy.dto.AuthDtos.AuthResponse;
import com.zingzing.pharmacy.dto.AuthDtos.LoginRequest;
import com.zingzing.pharmacy.dto.AuthDtos.RegisterRequest;
import com.zingzing.pharmacy.dto.UserDto;
import com.zingzing.pharmacy.exception.ApiException;
import com.zingzing.pharmacy.model.Role;
import com.zingzing.pharmacy.model.User;
import com.zingzing.pharmacy.repository.UserRepository;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.security.JwtService;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;

@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(AuthenticationManager authenticationManager, UserRepository userRepository,
                       PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.authenticationManager = authenticationManager;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        String email = normalizeEmail(request.email());
        Authentication auth = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(email, request.password()));
        AppUserPrincipal principal = (AppUserPrincipal) auth.getPrincipal();
        User user = userRepository.findById(principal.getId())
                .orElseThrow(() -> ApiException.notFound("Account not found"));
        user.setLastLoginAt(Instant.now());
        return new AuthResponse(jwtService.issue(principal), jwtService.ttlSeconds(), UserDto.from(user));
    }

    /** Self-registration always creates a USER account; only an admin can grant ADMIN. */
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String email = normalizeEmail(request.email());
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw ApiException.conflict("An account with this email already exists.");
        }
        User user = new User();
        user.setFullName(request.fullName().trim());
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setPhone(blankToNull(request.phone()));
        user.setAddress(blankToNull(request.address()));
        user.setRole(Role.USER);
        user.setEnabled(true);
        user.setLastLoginAt(Instant.now());
        userRepository.save(user);
        return new AuthResponse(jwtService.issue(new AppUserPrincipal(user)), jwtService.ttlSeconds(), UserDto.from(user));
    }

    @Transactional(readOnly = true)
    public UserDto me(Long userId) {
        return userRepository.findById(userId).map(UserDto::from)
                .orElseThrow(() -> ApiException.notFound("Account not found"));
    }

    static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
