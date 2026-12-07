package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.repository.UserAccountRepository;
import dev.fridman.siteaccess.security.JwtService;
import dev.fridman.siteaccess.web.dto.AuthDtos.LoginRequest;
import dev.fridman.siteaccess.web.dto.AuthDtos.LoginResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserAccountRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    @Transactional(readOnly = true)
    public LoginResponse login(LoginRequest request) {
        UserAccount user = users.findByUsername(request.username().trim())
                .filter(UserAccount::isEnabled)
                .orElseThrow(() -> new BadCredentialsException("Invalid username or password"));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BadCredentialsException("Invalid username or password");
        }
        return new LoginResponse(
                jwtService.issue(user),
                "Bearer",
                jwtService.ttlSeconds(),
                user.getUsername(),
                user.getRole().name());
    }
}
