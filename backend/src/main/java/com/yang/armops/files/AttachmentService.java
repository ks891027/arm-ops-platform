package com.yang.armops.files;

import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.missions.MissionRunRepository;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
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

    private final MinioClient minio;
    private final StorageProperties properties;
    private final AttachmentRepository repository;
    private final MissionRunRepository runRepository;
    private final AuditService auditService;
    private final TransactionTemplate transaction;
    private volatile boolean bucketReady;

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
        try {
            var stream = minio.getObject(GetObjectArgs.builder()
                    .bucket(properties.bucket()).object(attachment.getObjectKey()).build());
            return new Download(attachment, stream);
        } catch (Exception ex) {
            throw new StorageException("Could not read " + attachment.getFilename() + " from storage", ex);
        }
    }

    private void putObject(String key, MultipartFile file, String contentType) {
        try (var in = file.getInputStream()) {
            ensureBucket();
            minio.putObject(PutObjectArgs.builder()
                    .bucket(properties.bucket()).object(key)
                    .stream(in, file.getSize(), -1)
                    .contentType(contentType)
                    .build());
        } catch (Exception ex) {
            throw new StorageException("Could not store the file", ex);
        }
    }

    private synchronized void ensureBucket() throws Exception {
        if (bucketReady) {
            return;
        }
        var bucket = properties.bucket();
        if (!minio.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
            try {
                minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            } catch (ErrorResponseException ex) {
                // Another backend instance created it in the meantime: fine.
                if (!"BucketAlreadyOwnedByYou".equals(ex.errorResponse().code())) {
                    throw ex;
                }
            }
        }
        bucketReady = true;
    }

    private void removeObjectQuietly(String key) {
        try {
            minio.removeObject(RemoveObjectArgs.builder().bucket(properties.bucket()).object(key).build());
        } catch (Exception ex) {
            log.warn("Could not remove orphan object {}: {}", key, ex.getMessage());
        }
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
