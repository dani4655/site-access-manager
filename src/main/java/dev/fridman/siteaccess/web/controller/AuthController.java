package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.service.AuthService;
import dev.fridman.siteaccess.service.UserAdminService;
import dev.fridman.siteaccess.web.dto.AuthDtos.LoginRequest;
import dev.fridman.siteaccess.web.dto.AuthDtos.LoginResponse;
import dev.fridman.siteaccess.web.dto.UserDtos.UserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Auth")
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final UserAdminService users;

    @Operation(summary = "Exchange a username and password for a JWT. Repeated failures lock the username and the client IP.", security = {})
    @PostMapping("/auth/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        return authService.login(request, httpRequest.getRemoteAddr());
    }

    @Operation(summary = "Return the authenticated account")
    @GetMapping("/me")
    public UserResponse me() {
        return users.me();
    }
}
