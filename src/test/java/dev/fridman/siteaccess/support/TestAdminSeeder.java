package dev.fridman.siteaccess.support;

import dev.fridman.siteaccess.domain.Role;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.seed.test-admin", havingValue = "true")
public class TestAdminSeeder implements ApplicationRunner {

    public static final String USERNAME = "admin";
    public static final String PASSWORD = "TestAdmin#1";

    private final UserAccountRepository users;
    private final PasswordEncoder passwordEncoder;

    @Override
    public void run(ApplicationArguments args) {
        if (users.existsByUsername(USERNAME)) {
            return;
        }
        UserAccount admin = new UserAccount();
        admin.setUsername(USERNAME);
        admin.setPasswordHash(passwordEncoder.encode(PASSWORD));
        admin.setRole(Role.ADMIN);
        admin.setEnabled(true);
        users.save(admin);
    }
}
