package com.yang.armops.missions;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * @param program   compiled by the editor (see programs.Program); validated on the server
 * @param workspace Blockly workspace JSON, stored as-is so the program can be edited again
 */
public record SaveProgramRequest(
        @NotBlank @Size(max = 100) String name,
        @Size(max = 500) String description,
        @NotNull JsonNode program,
        @NotNull JsonNode workspace) {
}
