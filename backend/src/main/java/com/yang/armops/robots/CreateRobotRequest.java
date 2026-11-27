package com.yang.armops.robots;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateRobotRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Pattern(regexp = "https?://[^\\s/]+(:\\d+)?", message = "must look like http://host:port")
        String baseUrl) {
}
