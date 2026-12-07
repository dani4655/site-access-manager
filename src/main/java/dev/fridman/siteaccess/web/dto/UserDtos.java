package dev.fridman.siteaccess.web.dto;

import dev.fridman.siteaccess.domain.Role;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class UserDtos {

    private UserDtos() {
    }

    public record CreateUserRequest(
            @NotBlank @Size(min = 3, max = 80) @Pattern(regexp = "^[a-zA-Z0-9._-]+$") String username,
            @NotBlank @Size(min = 10, max = 72) String password,
            @NotNull Role role,
            Long personId) {
    }

    public record UserResponse(
            Long id,
            String username,
            String role,
            Long personId,
            String personName,
            boolean enabled) {
    }
}
