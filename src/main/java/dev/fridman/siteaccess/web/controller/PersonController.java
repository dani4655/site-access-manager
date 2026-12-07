package dev.fridman.siteaccess.web.controller;

import dev.fridman.siteaccess.domain.PersonType;
import dev.fridman.siteaccess.service.PersonService;
import dev.fridman.siteaccess.web.dto.PageResponse;
import dev.fridman.siteaccess.web.dto.PersonDtos.CreatePersonRequest;
import dev.fridman.siteaccess.web.dto.PersonDtos.CreateTrainingRequest;
import dev.fridman.siteaccess.web.dto.PersonDtos.PersonResponse;
import dev.fridman.siteaccess.web.dto.PersonDtos.TrainingResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "People")
@RestController
@RequestMapping("/api/v1/people")
@RequiredArgsConstructor
public class PersonController {

    private final PersonService people;

    @Operation(summary = "Register an employee, visitor, or contractor")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER','HOST_EMPLOYEE')")
    @PostMapping
    public ResponseEntity<PersonResponse> create(@Valid @RequestBody CreatePersonRequest request) {
        PersonResponse created = people.create(request);
        return ResponseEntity.created(URI.create("/api/v1/people/" + created.id())).body(created);
    }

    @Operation(summary = "Search people by name, company, email, document id, or employee number")
    @GetMapping
    public PageResponse<PersonResponse> search(
            @RequestParam(required = false) String query,
            @RequestParam(required = false) PersonType type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return people.search(query, type, page, size);
    }

    @Operation(summary = "Get a person")
    @GetMapping("/{id}")
    public PersonResponse get(@PathVariable Long id) {
        return people.get(id);
    }

    @Operation(summary = "Record a safety-training certificate")
    @PreAuthorize("hasAnyRole('ADMIN','SECURITY_MANAGER')")
    @PostMapping("/{id}/trainings")
    public ResponseEntity<TrainingResponse> addTraining(@PathVariable Long id, @Valid @RequestBody CreateTrainingRequest request) {
        TrainingResponse created = people.addTraining(id, request);
        return ResponseEntity.created(URI.create("/api/v1/people/" + id + "/trainings")).body(created);
    }

    @Operation(summary = "List safety-training certificates")
    @GetMapping("/{id}/trainings")
    public List<TrainingResponse> trainings(@PathVariable Long id) {
        return people.listTraining(id);
    }
}
