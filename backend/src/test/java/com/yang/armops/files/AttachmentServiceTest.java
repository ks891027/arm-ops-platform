package com.yang.armops.files;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AttachmentServiceTest {
    @Test
    void sanitizeStripsPathsAndUnsafeCharacters() {
        assertThat(AttachmentService.sanitize("../../etc/passwd")).isEqualTo("passwd");
        assertThat(AttachmentService.sanitize("C:\\logs\\turin gui.log")).isEqualTo("turin_gui.log");
        assertThat(AttachmentService.sanitize("照片 1.jpg")).isEqualTo("___1.jpg");
        assertThat(AttachmentService.sanitize("..")).isEqualTo("file");
        assertThat(AttachmentService.sanitize(null)).isEqualTo("file");
    }
}
