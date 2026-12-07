package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.ConflictException;
import dev.fridman.siteaccess.domain.NotFoundException;
import dev.fridman.siteaccess.domain.Person;
import dev.fridman.siteaccess.domain.PersonType;
import dev.fridman.siteaccess.domain.Role;
import dev.fridman.siteaccess.domain.SafetyTraining;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.repository.PersonRepository;
import dev.fridman.siteaccess.repository.SafetyTrainingRepository;
import dev.fridman.siteaccess.security.CurrentUser;
import dev.fridman.siteaccess.web.ResponseMapper;
import dev.fridman.siteaccess.web.dto.PageResponse;
import dev.fridman.siteaccess.web.dto.PersonDtos.CreatePersonRequest;
import dev.fridman.siteaccess.web.dto.PersonDtos.CreateTrainingRequest;
import dev.fridman.siteaccess.web.dto.PersonDtos.PersonResponse;
import dev.fridman.siteaccess.web.dto.PersonDtos.TrainingResponse;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PersonService {

    private final PersonRepository people;
    private final SafetyTrainingRepository trainings;
    private final CurrentUser currentUser;
    private final AuditService audit;
    private final ResponseMapper mapper;

    @Transactional
    public PersonResponse create(CreatePersonRequest request) {
        UserAccount actor = currentUser.require();
        if (actor.getRole() == Role.HOST_EMPLOYEE && request.personType() == PersonType.EMPLOYEE) {
            throw new AccessDeniedException("Hosts cannot create employee records");
        }
        String email = normalizeEmail(request.email());
        String employeeNumber = Texts.blankToNull(request.employeeNumber());
        String company = Texts.blankToNull(request.company());
        String documentId = Texts.blankToNull(request.documentId());
        if (request.personType() == PersonType.EMPLOYEE) {
            if (employeeNumber == null) {
                throw new BusinessRuleException("EMPLOYEE_NUMBER_REQUIRED", "Employees need an employee number");
            }
        } else {
            if (company == null) {
                throw new BusinessRuleException("COMPANY_REQUIRED", "Visitors and contractors need a company");
            }
            if (documentId == null) {
                throw new BusinessRuleException("DOCUMENT_REQUIRED", "Visitors and contractors need a document id for the gate");
            }
        }
        if (email != null && people.existsByEmailIgnoreCase(email)) {
            throw new ConflictException("A person with this email already exists");
        }
        if (employeeNumber != null && people.existsByEmployeeNumber(employeeNumber)) {
            throw new ConflictException("A person with this employee number already exists");
        }

        Person person = new Person();
        person.setPersonType(request.personType());
        person.setFullName(request.fullName().trim());
        person.setEmail(email);
        person.setPhone(Texts.blankToNull(request.phone()));
        person.setCompany(company);
        person.setDocumentId(documentId);
        person.setEmployeeNumber(employeeNumber);
        person.setDepartment(Texts.blankToNull(request.department()));
        person.setJobTitle(Texts.blankToNull(request.jobTitle()));
        person.setActive(true);
        people.save(person);
        audit.record(actor, AuditActions.PERSON_CREATED, AuditActions.PERSON, person.getId().toString(), null,
                person.getPersonType() + " " + person.getFullName());
        return mapper.person(person);
    }

    @Transactional(readOnly = true)
    public PersonResponse get(Long id) {
        currentUser.require();
        return mapper.person(load(id));
    }

    @Transactional(readOnly = true)
    public PageResponse<PersonResponse> search(String query, PersonType type, int page, int size) {
        currentUser.require();
        String q = Texts.blankToNull(query);
        Specification<Person> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (type != null) {
                predicates.add(cb.equal(root.get("personType"), type));
            }
            if (q != null) {
                String like = "%" + q.toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("fullName")), like),
                        cb.like(cb.lower(cb.coalesce(root.get("company"), "")), like),
                        cb.like(cb.lower(cb.coalesce(root.get("email"), "")), like),
                        cb.equal(root.get("documentId"), q),
                        cb.equal(root.get("employeeNumber"), q)));
            }
            if (predicates.isEmpty()) {
                return cb.conjunction();
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        return PageResponse.of(people.findAll(spec, Pages.of(page, size, Sort.by("fullName").ascending()))
                .map(mapper::person));
    }

    @Transactional
    public TrainingResponse addTraining(Long personId, CreateTrainingRequest request) {
        UserAccount actor = currentUser.require();
        Person person = load(personId);
        if (request.validUntil().isBefore(request.completedOn())) {
            throw new BusinessRuleException("TRAINING_DATES", "validUntil cannot be before completedOn");
        }
        SafetyTraining training = new SafetyTraining();
        training.setPerson(person);
        training.setTrainingCode(request.trainingCode());
        training.setCompletedOn(request.completedOn());
        training.setValidUntil(request.validUntil());
        training.setCertificateRef(Texts.blankToNull(request.certificateRef()));
        trainings.save(training);
        audit.record(actor, AuditActions.TRAINING_RECORDED, AuditActions.PERSON, person.getId().toString(), null,
                request.trainingCode() + " until " + request.validUntil());
        return mapper.training(training);
    }

    @Transactional(readOnly = true)
    public List<TrainingResponse> listTraining(Long personId) {
        currentUser.require();
        load(personId);
        return trainings.findByPerson_IdOrderByValidUntilDesc(personId).stream().map(mapper::training).toList();
    }

    public Person load(Long id) {
        return people.findById(id).orElseThrow(() -> new NotFoundException("Person " + id + " was not found"));
    }

    private static String normalizeEmail(String email) {
        String value = Texts.blankToNull(email);
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }
}
