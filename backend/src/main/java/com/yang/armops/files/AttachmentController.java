package com.yang.armops.files;

import com.yang.armops.common.ErrorDto;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
@Tag(name = "Attachments")
public class AttachmentController {
    private final AttachmentService attachmentService;

    @PostMapping(value = "/runs/{runId}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.CREATED)
    public AttachmentDto upload(@PathVariable Long runId, @RequestParam("file") MultipartFile file) {
        return attachmentService.upload(runId, file);
    }

    @GetMapping("/runs/{runId}/attachments")
    @PreAuthorize("hasRole('VIEWER')")
    public List<AttachmentDto> list(@PathVariable Long runId) {
        return attachmentService.list(runId);
    }

    /** Streams through the backend so object storage never has to be reachable from browsers. */
    @GetMapping("/attachments/{id}/content")
    @PreAuthorize("hasRole('VIEWER')")
    public ResponseEntity<InputStreamResource> download(@PathVariable Long id) {
        var download = attachmentService.open(id);
        var attachment = download.attachment();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(attachment.getFilename(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(attachment.getContentType()))
                .contentLength(attachment.getSizeBytes())
                .body(new InputStreamResource(download.content()));
    }

    @ExceptionHandler(StorageException.class)
    public ResponseEntity<ErrorDto> handleStorage(StorageException ex) {
        log.error("Object storage error", ex);
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorDto(ex.getMessage()));
    }
}
