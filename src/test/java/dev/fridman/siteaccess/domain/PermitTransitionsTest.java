package dev.fridman.siteaccess.domain;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PermitTransitionsTest {

    @Test
    void rejectsAnIllegalTransition() {
        assertThatThrownBy(() -> PermitTransitions.require(PermitStatus.APPROVED, PermitStatus.REQUESTED, "approve"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("APPROVED");
    }

    @Test
    void allowsTheExpectedStatus() {
        PermitTransitions.require(PermitStatus.REQUESTED, PermitStatus.REQUESTED, "approve");
    }
}
