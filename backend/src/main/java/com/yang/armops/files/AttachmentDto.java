package com.yang.armops.files;

import java.time.Instant;

public record AttachmentDto(Long id, Long runId, String filename, String contentType, long sizeBytes,
                            Long uploadedBy, Instant createdAt) {
    static AttachmentDto from(Attachment a) {
        return new AttachmentDto(a.getId(), a.getRunId(), a.getFilename(), a.getContentType(), a.getSizeBytes(),
                a.getUploadedBy(), a.getCreatedAt());
    }
}
