package dev.fridman.siteaccess;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class DemoPasswordHashTest {

    static final String DEMO_PASSWORD = "Demo#Access1";
    static final String DEMO_HASH = "$2a$10$N/k17E0ba5FaMUGRBpAfmOCt0S625UxBoE0kp.R29QTDZHah4Dtdm";

    @Test
    void seededHashMatchesTheDocumentedDemoPassword() {
        assertThat(new BCryptPasswordEncoder().matches(DEMO_PASSWORD, DEMO_HASH)).isTrue();
    }
}
