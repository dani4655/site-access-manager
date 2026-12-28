package dev.fridman.siteaccess.audit.archive;

import dev.fridman.siteaccess.config.AuditArchiveProperties;
import dev.fridman.siteaccess.domain.BusinessRuleException;
import dev.fridman.siteaccess.domain.Role;
import dev.fridman.siteaccess.security.CurrentUser;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class AuditArchiveVerificationService {

    private final AuditArchiveProperties properties;
    private final S3AuditArchiveStorage storage;
    private final CurrentUser currentUser;
    private final AuditArchiveChainVerifier verifier;

    @Autowired
    public AuditArchiveVerificationService(
            AuditArchiveProperties properties,
            ObjectProvider<S3AuditArchiveStorage> storage,
            ObjectProvider<CurrentUser> currentUser) {
        this(properties, storage.getIfAvailable(), currentUser.getIfAvailable());
    }

    public AuditArchiveVerificationService(
            AuditArchiveProperties properties, S3AuditArchiveStorage storage, CurrentUser currentUser) {
        this.properties = properties;
        this.storage = storage;
        this.currentUser = currentUser;
        this.verifier = new AuditArchiveChainVerifier();
    }

    public AuditArchiveVerification verifyAsAdmin(String date) {
        if (currentUser != null && currentUser.require().getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Audit archive verification is limited to ADMIN");
        }
        return verify(parseDate(date));
    }

    public AuditArchiveVerification verify(LocalDate date) {
        if (!properties.enabled()) {
            throw new BusinessRuleException("AUDIT_ARCHIVE_DISABLED", "Audit archive is disabled");
        }
        if (storage == null) {
            throw new BusinessRuleException("AUDIT_ARCHIVE_DISABLED", "Audit archive storage is not configured");
        }
        String prefix = properties.normalizedPrefix();
        Optional<byte[]> gzip = storage.get(AuditArchiveKeys.segmentKey(prefix, date));
        Optional<byte[]> manifestBytes = storage.get(AuditArchiveKeys.manifestKey(prefix, date));
        if (gzip.isEmpty() || manifestBytes.isEmpty()) {
            return AuditArchiveVerification.broken(
                    date.toString(),
                    0L,
                    0L,
                    null,
                    null,
                    AuditArchiveVerification.CONTINUITY_ABSENT,
                    null,
                    null,
                    null,
                    null,
                    AuditArchiveVerification.MISSING_OBJECT);
        }
        AuditArchiveManifest manifest = AuditArchiveManifestFactory.fromJsonBytes(manifestBytes.get());
        AuditArchiveManifest previous = storage.get(AuditArchiveKeys.manifestKey(prefix, date.minusDays(1)))
                .map(AuditArchiveManifestFactory::fromJsonBytes)
                .orElse(null);
        return verifier.verify(manifest, gzip.get(), previous);
    }

    public static LocalDate parseDate(String date) {
        try {
            return LocalDate.parse(date);
        } catch (DateTimeParseException exception) {
            throw new BusinessRuleException("AUDIT_ARCHIVE_DATE", "date must be YYYY-MM-DD");
        }
    }
}
