package dev.fridman.siteaccess.domain;

public enum ZoneSensitivity {
    PUBLIC,
    CONTROLLED,
    RESTRICTED,
    CRITICAL;

    public boolean isRestricted() {
        return this == RESTRICTED || this == CRITICAL;
    }
}
