package dev.fridman.siteaccess.web.dto;

import dev.fridman.siteaccess.domain.PersonType;
import dev.fridman.siteaccess.domain.TrainingCode;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;

public final class PersonDtos {

    private PersonDtos() {
    }

    public record CreatePersonRequest(
            @NotNull PersonType personType,
            @NotBlank @Size(max = 200) String fullName,
            @Email @Size(max = 200) String email,
            @Size(max = 40) String phone,
            @Size(max = 200) String company,
            @Size(max = 64) String documentId,
            @Size(max = 64) String employeeNumber,
            @Size(max = 120) String department,
            @Size(max = 120) String jobTitle) {
    }

    public record PersonResponse(
            Long id,
            String personType,
            String fullName,
            String email,
            String phone,
            String company,
            String documentId,
            String employeeNumber,
            String department,
            String jobTitle,
            boolean active,
            Instant createdAt) {
    }

    public record CreateTrainingRequest(
            @NotNull TrainingCode trainingCode,
            @NotNull LocalDate completedOn,
            @NotNull LocalDate validUntil,
            @Size(max = 80) String certificateRef) {
    }

    public record TrainingResponse(
            Long id,
            String trainingCode,
            LocalDate completedOn,
            LocalDate validUntil,
            String certificateRef) {
    }
}
