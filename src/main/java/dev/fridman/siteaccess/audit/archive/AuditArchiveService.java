package dev.fridman.siteaccess.audit.archive;

import dev.fridman.siteaccess.config.AuditArchiveProperties;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "app.audit.archive", name = "enabled", havingValue = "true")
public class AuditArchiveService {

    private static final Logger log = LoggerFactory.getLogger(AuditArchiveService.class);

    private static final String GZIP_TYPE = "application/gzip";
    private static final String JSON_TYPE = "application/json";

    private final AuditArchiveProperties properties;
    private final AuditArchiveSegmentStore segments;
    private final S3AuditArchiveStorage storage;
    private final AuditArchiveLock lock;
    private final Clock clock;

    public AuditArchiveService(
            AuditArchiveProperties properties,
            AuditArchiveSegmentStore segments,
            S3AuditArchiveStorage storage,
            AuditArchiveLock lock,
            Clock clock) {
        this.properties = properties;
        this.segments = segments;
        this.storage = storage;
        this.lock = lock;
        this.clock = clock;
    }

    public AuditArchiveExportResult archivePreviousUtcDay() {
        LocalDate yesterday = LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(1);
        return archive(yesterday);
    }

    public AuditArchiveExportResult archive(LocalDate date) {
        return lock.tryWithLock(() -> exportLocked(date), AuditArchiveExportResult.lockedOut(date.toString()));
    }

    private AuditArchiveExportResult exportLocked(LocalDate date) {
        String prefix = properties.normalizedPrefix();
        String segmentKey = AuditArchiveKeys.segmentKey(prefix, date);
        String manifestKey = AuditArchiveKeys.manifestKey(prefix, date);
        Optional<byte[]> existingSegment = storage.get(segmentKey);
        Optional<byte[]> existingManifest = storage.get(manifestKey);
        if (existingSegment.isPresent() && existingManifest.isPresent()) {
            return skipIfIntact(date, existingSegment.get(), existingManifest.get());
        }
        PreparedSegment prepared = prepare(date);
        if (existingSegment.isPresent() || existingManifest.isPresent()) {
            return completePartial(date, segmentKey, manifestKey, existingSegment, existingManifest, prepared);
        }
        storage.put(segmentKey, prepared.gzip(), GZIP_TYPE);
        storage.put(manifestKey, prepared.manifestBytes(), JSON_TYPE);
        log.info("Archived audit segment {} records={} sha256={}", date, prepared.manifest().recordCount(),
                prepared.manifest().sha256());
        return AuditArchiveExportResult.uploaded(
                date.toString(), prepared.manifest().recordCount(), prepared.manifest().sha256());
    }

    private AuditArchiveExportResult skipIfIntact(LocalDate date, byte[] gzip, byte[] manifestBytes) {
        AuditArchiveManifest stored = AuditArchiveManifestFactory.fromJsonBytes(manifestBytes);
        String actual = AuditArchiveJsonl.sha256(gzip);
        if (!actual.equals(stored.sha256()) || !date.toString().equals(stored.date())) {
            throw new IllegalStateException(
                    "Archived audit segment " + date + " exists but the stored checksum does not match the manifest");
        }
        log.info("Audit segment {} is already archived; skipping re-upload", date);
        return AuditArchiveExportResult.skipped(date.toString(), stored.recordCount(), stored.sha256());
    }

    private AuditArchiveExportResult completePartial(
            LocalDate date,
            String segmentKey,
            String manifestKey,
            Optional<byte[]> existingSegment,
            Optional<byte[]> existingManifest,
            PreparedSegment prepared) {
        if (existingSegment.isPresent() && existingManifest.isEmpty()) {
            String actual = AuditArchiveJsonl.sha256(existingSegment.get());
            if (!actual.equals(prepared.manifest().sha256())) {
                throw new IllegalStateException(
                        "Archived audit segment " + date + " is incomplete and the stored gzip does not match");
            }
            storage.put(manifestKey, prepared.manifestBytes(), JSON_TYPE);
            return AuditArchiveExportResult.uploaded(
                    date.toString(), prepared.manifest().recordCount(), prepared.manifest().sha256());
        }
        if (existingManifest.isPresent() && existingSegment.isEmpty()) {
            AuditArchiveManifest stored = AuditArchiveManifestFactory.fromJsonBytes(existingManifest.get());
            if (!AuditArchiveManifestFactory.sameContent(stored, prepared.manifest())) {
                throw new IllegalStateException(
                        "Archived audit manifest " + date + " exists without a matching segment");
            }
            storage.put(segmentKey, prepared.gzip(), GZIP_TYPE);
            return AuditArchiveExportResult.uploaded(
                    date.toString(), prepared.manifest().recordCount(), prepared.manifest().sha256());
        }
        throw new IllegalStateException("Archived audit segment " + date + " is incomplete");
    }

    PreparedSegment prepare(LocalDate date) {
        List<AuditArchiveEntry> entries = segments.loadDay(
                AuditArchiveManifestFactory.startOfUtcDay(date),
                AuditArchiveManifestFactory.startOfNextUtcDay(date));
        String previous = previousSegmentLastHash(date, entries);
        byte[] gzip = AuditArchiveJsonl.gzip(entries);
        String sha256 = AuditArchiveJsonl.sha256(gzip);
        AuditArchiveManifest manifest = AuditArchiveManifestFactory.create(date, entries, previous, sha256);
        return new PreparedSegment(gzip, manifest, AuditArchiveManifestFactory.toJsonBytes(manifest));
    }

    private String previousSegmentLastHash(LocalDate date, List<AuditArchiveEntry> entries) {
        String previousKey = AuditArchiveKeys.manifestKey(properties.normalizedPrefix(), date.minusDays(1));
        Optional<byte[]> previousManifest = storage.get(previousKey);
        if (previousManifest.isPresent()) {
            return AuditArchiveManifestFactory.fromJsonBytes(previousManifest.get()).lastHash();
        }
        if (!entries.isEmpty()) {
            return entries.get(0).prevHash();
        }
        return segments.lastHashBefore(AuditArchiveManifestFactory.startOfUtcDay(date));
    }

    record PreparedSegment(byte[] gzip, AuditArchiveManifest manifest, byte[] manifestBytes) {
    }
}
