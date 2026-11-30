package com.yang.armops.models;

import com.fasterxml.jackson.databind.JsonNode;
import com.yang.armops.robots.RobotDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
@Tag(name = "Robot models and simulation")
public class RobotModelController {
    private final RobotModelService modelService;
    private final SimulationService simulationService;

    public record SimulateRequest(String name) {
    }

    @GetMapping("/robot-models")
    @PreAuthorize("hasRole('VIEWER')")
    public List<RobotModelDto> list() {
        return modelService.list();
    }

    @PostMapping(value = "/robot-models", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Upload a .zip (URDF + meshes, optional robot.yaml) or a single .urdf")
    public RobotModelDto upload(@RequestParam String name, @RequestParam("file") MultipartFile file) {
        return modelService.upload(name, file);
    }

    @GetMapping("/robot-models/{id}")
    @PreAuthorize("hasRole('VIEWER')")
    public RobotModelDto get(@PathVariable Long id) {
        return modelService.get(id);
    }

    @PutMapping("/robot-models/{id}/params")
    @PreAuthorize("hasRole('OPERATOR')")
    public RobotModelDto updateParams(@PathVariable Long id, @Valid @RequestBody SimParams params) {
        return modelService.updateParams(id, params);
    }

    @DeleteMapping("/robot-models/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        modelService.delete(id);
    }

    /** The normalised URDF; mesh paths are relative to /api/robot-models/{id}/files/. */
    @GetMapping(value = "/robot-models/{id}/urdf", produces = MediaType.APPLICATION_XML_VALUE)
    @PreAuthorize("hasRole('VIEWER')")
    public String urdf(@PathVariable Long id) {
        return modelService.urdf(id);
    }

    @GetMapping("/robot-models/{id}/files/**")
    @PreAuthorize("hasRole('VIEWER')")
    public ResponseEntity<InputStreamResource> file(@PathVariable Long id, HttpServletRequest request) {
        var full = (String) request.getAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE);
        var path = full.substring(full.indexOf("/files/") + "/files/".length());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(RobotModelService.contentType(path)))
                .header("Cache-Control", "private, max-age=3600")
                .body(new InputStreamResource(modelService.file(id, path)));
    }

    @PostMapping("/robot-models/{id}/simulate")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Start a simulated robot running this model on a free simulation runtime")
    public RobotDto simulate(@PathVariable Long id, @RequestBody(required = false) SimulateRequest request) {
        return simulationService.simulate(id, request == null ? null : request.name());
    }

    @GetMapping("/simulation/runtimes")
    @PreAuthorize("hasRole('VIEWER')")
    public List<SimulationService.RuntimeSlot> runtimes() {
        return simulationService.slots();
    }

    @PostMapping("/robots/{id}/simulation/reload")
    @PreAuthorize("hasRole('OPERATOR')")
    public RobotDto reload(@PathVariable Long id) {
        return simulationService.reload(id);
    }

    @GetMapping("/robots/{id}/simulation")
    @PreAuthorize("hasRole('VIEWER')")
    public JsonNode simulationStatus(@PathVariable Long id) {
        return simulationService.status(id);
    }
}
