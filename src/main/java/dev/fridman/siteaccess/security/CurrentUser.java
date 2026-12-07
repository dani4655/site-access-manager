package dev.fridman.siteaccess.security;

import dev.fridman.siteaccess.domain.NotFoundException;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class CurrentUser {

    private final UserAccountRepository users;

    public UserAccount require() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || authentication.getName() == null) {
            throw new AuthenticationCredentialsNotFoundException("Authentication is required");
        }
        UserAccount account = users.findByUsername(authentication.getName())
                .orElseThrow(() -> new NotFoundException("Authenticated user no longer exists"));
        if (!account.isEnabled()) {
            throw new AccessDeniedException("Account is disabled");
        }
        return account;
    }
}
