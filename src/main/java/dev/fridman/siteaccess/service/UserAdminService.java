package dev.fridman.siteaccess.service;

import dev.fridman.siteaccess.domain.AuditActions;
import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.ConflictException;
import dev.fridman.siteaccess.domain.Person;
import dev.fridman.siteaccess.domain.PersonType;
import dev.fridman.siteaccess.domain.Role;
import dev.fridman.siteaccess.domain.UserAccount;
import dev.fridman.siteaccess.repository.UserAccountRepository;
import dev.fridman.siteaccess.security.CurrentUser;
import dev.fridman.siteaccess.web.ResponseMapper;
import dev.fridman.siteaccess.web.dto.PageResponse;
import dev.fridman.siteaccess.web.dto.UserDtos.CreateUserRequest;
import dev.fridman.siteaccess.web.dto.UserDtos.UserResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserAdminService {

    private final UserAccountRepository users;
    private final PersonService people;
    private final CurrentUser currentUser;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;
    private final ResponseMapper mapper;

    @Transactional
    public UserResponse create(CreateUserRequest request) {
        UserAccount actor = currentUser.require();
        if (users.existsByUsername(request.username())) {
            throw new ConflictException("Username already exists");
        }
        Person person = null;
        if (request.role() != Role.ADMIN && request.personId() == null) {
            throw new BusinessRuleException("PERSON_REQUIRED", "This role must be linked to an employee record");
        }
        if (request.personId() != null) {
            person = people.load(request.personId());
            if (person.getPersonType() != PersonType.EMPLOYEE) {
                throw new BusinessRuleException("PERSON_NOT_EMPLOYEE", "Accounts can only be linked to employees");
            }
        }
        UserAccount account = new UserAccount();
        account.setUsername(request.username().trim());
        account.setPasswordHash(passwordEncoder.encode(request.password()));
        account.setRole(request.role());
        account.setPerson(person);
        account.setEnabled(true);
        users.save(account);
        audit.record(actor, AuditActions.USER_CREATED, AuditActions.USER, account.getId().toString(), null,
                account.getUsername() + " " + account.getRole());
        return mapper.user(account);
    }

    @Transactional(readOnly = true)
    public PageResponse<UserResponse> list(int page, int size) {
        currentUser.require();
        return PageResponse.of(users.findAll(Pages.of(page, size, Sort.by("username").ascending())).map(mapper::user));
    }

    @Transactional(readOnly = true)
    public UserResponse me() {
        return mapper.user(currentUser.require());
    }
}
