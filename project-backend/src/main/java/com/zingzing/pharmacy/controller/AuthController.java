package com.zingzing.pharmacy.controller;

import com.zingzing.pharmacy.dto.AuthDtos.AuthResponse;
import com.zingzing.pharmacy.dto.AuthDtos.LoginRequest;
import com.zingzing.pharmacy.dto.AuthDtos.RegisterRequest;
import com.zingzing.pharmacy.dto.UserDto;
import com.zingzing.pharmacy.security.AppUserPrincipal;
import com.zingzing.pharmacy.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        return authService.register(request);
    }

    @GetMapping("/me")
    public UserDto me(@AuthenticationPrincipal AppUserPrincipal principal) {
        return authService.me(principal.getId());
    }
}
