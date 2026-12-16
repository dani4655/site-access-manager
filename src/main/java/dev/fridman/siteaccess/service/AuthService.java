package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.repository.UserAccountRepository;
import dev.fridman.siteaccess.security.JwtService;
import dev.fridman.siteaccess.service.LoginRateLimiter.Lockout;
import dev.fridman.siteaccess.web.dto.AuthDtos.LoginRequest;
import dev.fridman.siteaccess.web.dto.AuthDtos.LoginResponse;
import dev.fridman.siteaccess.web.error.LoginLockedException;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class AuthService {

    private final UserAccountRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LoginRateLimiter limiter;
    private final AuditService audit;
    private final ProtectionMetrics metrics;

    public AuthService(
            UserAccountRepository users,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            LoginRateLimiter limiter,
            AuditService audit,
            ProtectionMetrics metrics) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.limiter = limiter;
        this.audit = audit;
        this.metrics = metrics;
    }

    public LoginResponse login(LoginRequest request, String clientIp) {
        String username = request.username().trim();
        String ip = normalizeIp(clientIp);
        try {
            Optional<Lockout> active = limiter.currentLock(username, ip);
            if (active.isPresent()) {
                rejectLocked(username, ip, countIpWhileUsernameIsLocked(ip, active.get()));
            }
        } catch (RuntimeException exception) {
            if (!RedisFailures.isRedis(exception)) {
                throw exception;
            }
            // A cache outage must not lock the booth out of the API. Brute-force limiting is skipped.
            log.warn("Redis unavailable; login will proceed without the failure window", exception);
            metrics.redisFallback("login");
            return authenticate(request);
        }

        try {
            LoginResponse response = authenticate(request);
            clearFailures(username, ip);
            return response;
        } catch (BadCredentialsException exception) {
            recordFailedAttempt(username, ip);
            throw exception;
        }
    }

    private LoginResponse authenticate(LoginRequest request) {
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

    private void clearFailures(String username, String ip) {
        try {
            limiter.reset(username, ip);
        } catch (RuntimeException exception) {
            if (!RedisFailures.isRedis(exception)) {
                throw exception;
            }
            log.warn("Redis unavailable; a successful login could not clear the failure window", exception);
            metrics.redisFallback("login");
        }
    }

    /**
     * A locked username stays locked without growing that account's window.
     * The same attempt still counts toward the higher IP limit, until the address itself is locked.
     */
    private Lockout countIpWhileUsernameIsLocked(String ip, Lockout lock) {
        if (lock.scope().contains("ip")) {
            return lock;
        }
        Optional<Lockout> ipLock = limiter.recordIpFailure(ip);
        if (ipLock.isEmpty()) {
            return lock;
        }
        return new Lockout("username+ip", Math.max(lock.retryAfterSeconds(), ipLock.get().retryAfterSeconds()));
    }

    private void recordFailedAttempt(String username, String ip) {
        try {
            Optional<Lockout> lock = limiter.recordFailure(username, ip);
            if (lock.isPresent()) {
                rejectLocked(username, ip, lock.get());
            }
        } catch (LoginLockedException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            if (!RedisFailures.isRedis(exception)) {
                throw exception;
            }
            log.warn("Redis unavailable; a failed login was not added to the failure window", exception);
            metrics.redisFallback("login");
        }
    }

    private void rejectLocked(String username, String ip, Lockout lock) {
        String detail = "scope=" + lock.scope() + " ip=" + sanitize(ip) + " retryAfterSeconds=" + lock.retryAfterSeconds();
        audit.recordLoginLocked(username, detail);
        metrics.lockout(lock.scope());
        throw new LoginLockedException(lock.retryAfterSeconds());
    }

    private static String normalizeIp(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return "unknown";
        }
        return clientIp.trim();
    }

    private static String sanitize(String value) {
        String cleaned = value.replaceAll("[^\\x20-\\x7E]", "");
        if (cleaned.length() > 64) {
            return cleaned.substring(0, 64);
        }
        return cleaned;
    }
}
