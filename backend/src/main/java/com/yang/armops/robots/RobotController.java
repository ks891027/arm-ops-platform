package com.yang.armops.robots;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/robots")
@RequiredArgsConstructor
@Tag(name = "Robots")
public class RobotController {
    private final RobotService robotService;
    private final RobotControlService controlService;

    @GetMapping
    @PreAuthorize("hasRole('VIEWER')")
    public List<RobotDto> list() {
        return robotService.list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('VIEWER')")
    public RobotDto get(@PathVariable Long id) {
        return robotService.get(id);
    }

    @GetMapping("/{id}/events")
    @PreAuthorize("hasRole('VIEWER')")
    public Page<RobotEventDto> events(@PathVariable Long id, @PageableDefault(size = 50) Pageable pageable) {
        return robotService.events(id, pageable);
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public RobotDto create(@Valid @RequestBody CreateRobotRequest request) {
        return robotService.create(request);
    }

    @PostMapping("/{id}/move")
    @PreAuthorize("hasRole('OPERATOR')")
    @Operation(summary = "Move the simulated arm (jog, go to a pose); refused while a task runs")
    public Map<String, Object> move(@PathVariable Long id, @Valid @RequestBody ManualMoveRequest request) {
        var handle = controlService.move(id, request);
        return Map.of("motionId", handle.motionId() == null ? -1 : handle.motionId());
    }

    public record IoRequest(@NotBlank @Size(max = 30) String pin, @Min(0) @Max(1) int state) {
    }

    @PostMapping("/{id}/io")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setIo(@PathVariable Long id, @Valid @RequestBody IoRequest request) {
        controlService.setIo(id, request.pin(), request.state());
    }

    @PostMapping("/{id}/stop")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void stop(@PathVariable Long id) {
        controlService.stop(id);
    }

    @PutMapping("/{id}/enabled")
    @PreAuthorize("hasRole('ADMIN')")
    public RobotDto setEnabled(@PathVariable Long id, @RequestParam boolean value) {
        return robotService.setEnabled(id, value);
    }
}
