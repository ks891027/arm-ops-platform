package com.yang.armops.files;

import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.missions.MissionRunRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Uploads go to object storage first, outside any database transaction (a
 * 200 MB upload must not hold a DB connection), then the metadata row and the
 * audit entry are written in one short transaction. If that fails the object
 * is deleted again, so storage never keeps files the database does not know.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AttachmentService {
    /** Photos, rosbag2 (.mcap / .db3), zipped logs, text logs, config. */
    private static final Set<String> ALLOWED_EXTENSIONS =
            Set.of("jpg", "jpeg", "png", "webp", "mcap", "db3", "zip", "log", "txt", "yaml", "yml", "csv");

    private final ObjectStore objectStore;
    private final AttachmentRepository repository;
    private final MissionRunRepository runRepository;
    private final AuditService auditService;
    private final TransactionTemplate transaction;

    public record Download(Attachment attachment, InputStream content) {
    }

    public AttachmentDto upload(Long runId, MultipartFile file) {
        if (!runRepository.existsById(runId)) {
            throw new NotFoundException("Run " + runId + " not found");
        }
        if (file.isEmpty()) {
            throw new IllegalArgumentException("File is empty");
        }
        var filename = sanitize(file.getOriginalFilename());
        var extension = extension(filename);
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("File type ." + extension + " is not allowed");
        }

        var key = "runs/%d/%s-%s".formatted(runId, UUID.randomUUID(), filename);
        var contentType = file.getContentType() == null ? "application/octet-stream" : file.getContentType();
        putObject(key, file, contentType);

        try {
            return transaction.execute(status -> {
                var attachment = new Attachment();
                attachment.setRunId(runId);
                attachment.setObjectKey(key);
                attachment.setFilename(filename);
                attachment.setContentType(contentType);
                attachment.setSizeBytes(file.getSize());
                attachment.setUploadedBy(CurrentUser.id());
                repository.saveAndFlush(attachment);
                auditService.record("FILE_UPLOADED", "mission_run", runId, filename + " (" + file.getSize() + " B)");
                return AttachmentDto.from(attachment);
            });
        } catch (RuntimeException ex) {
            removeObjectQuietly(key);
            throw ex;
        }
    }

    @Transactional(readOnly = true)
    public List<AttachmentDto> list(Long runId) {
        return repository.findByRunIdOrderByIdDesc(runId).stream().map(AttachmentDto::from).toList();
    }

    public Download open(Long id) {
        var attachment = repository.findById(id).orElseThrow(() -> new NotFoundException("Attachment " + id + " not found"));
        var stream = objectStore.get(attachment.getObjectKey());
        if (stream == null) {
            throw new NotFoundException("The file of attachment " + id + " is missing in storage");
        }
        return new Download(attachment, stream);
    }

    private void putObject(String key, MultipartFile file, String contentType) {
        try (var in = file.getInputStream()) {
            objectStore.put(key, in, file.getSize(), contentType);
        } catch (java.io.IOException ex) {
            throw new StorageException("Could not store the file", ex);
        }
    }

    private void removeObjectQuietly(String key) {
        objectStore.remove(key);
    }

    /** Keep only the last path segment and safe characters (no "../", no control chars). */
    static String sanitize(String original) {
        var name = original == null ? "file" : original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.isBlank() || name.chars().allMatch(c -> c == '.')) {
            name = "file";
        }
        return name.length() > 150 ? name.substring(name.length() - 150) : name;
    }

    private static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
