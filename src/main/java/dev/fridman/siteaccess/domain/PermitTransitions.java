package dev.fridman.siteaccess.domain;

public final class PermitTransitions {

    private PermitTransitions() {
    }

    public static void require(PermitStatus actual, PermitStatus expected, String action) {
        if (actual != expected) {
            throw new ConflictException("Cannot " + action + " a permit in status " + actual);
        }
    }
}
