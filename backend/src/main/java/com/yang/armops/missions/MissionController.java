package com.yang.armops.missions;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
@Tag(name = "Missions")
public class MissionController {
    private final MissionService missionService;
    private final MissionRunService runService;

    public record StartRunRequest(@NotNull Long robotId) {
    }

    @GetMapping("/missions")
    @PreAuthorize("hasRole('VIEWER')")
    public List<MissionDto> list() {
        return missionService.list();
    }

    @GetMapping("/missions/{id}")
    @PreAuthorize("hasRole('VIEWER')")
    public MissionDto get(@PathVariable Long id) {
        return missionService.get(id);
    }

    @PostMapping("/missions")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.CREATED)
    public MissionDto create(@Valid @RequestBody CreateMissionRequest request) {
        return missionService.create(request);
    }

    @PostMapping("/missions/programs")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Save a new block program (compiled program + Blockly workspace)")
    public MissionDto createProgram(@Valid @RequestBody SaveProgramRequest request) {
        return missionService.createProgram(request);
    }

    @PutMapping("/missions/{id}/program")
    @PreAuthorize("hasRole('OPERATOR')")
    public MissionDto updateProgram(@PathVariable Long id, @Valid @RequestBody SaveProgramRequest request) {
        return missionService.updateProgram(id, request);
    }

    @DeleteMapping("/missions/{id}")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        missionService.delete(id);
    }

    @PostMapping("/missions/{id}/runs")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Queues the mission on a robot. Follow it via GET /api/runs/{id} or /topic/runs.")
    public MissionRunDto start(@PathVariable Long id, @Valid @RequestBody StartRunRequest request) {
        return runService.start(id, request.robotId());
    }

    @GetMapping("/runs")
    @PreAuthorize("hasRole('VIEWER')")
    public Page<MissionRunDto> runs(@RequestParam(required = false) Long robotId,
                                    @PageableDefault(size = 20) Pageable pageable) {
        return runService.list(robotId, pageable);
    }

    @GetMapping("/runs/{runId}")
    @PreAuthorize("hasRole('VIEWER')")
    public MissionRunDto run(@PathVariable Long runId) {
        return runService.get(runId);
    }

    @GetMapping("/runs/{runId}/logs")
    @PreAuthorize("hasRole('VIEWER')")
    public List<RunLogDto> logs(@PathVariable Long runId) {
        return runService.logs(runId);
    }

    @PostMapping("/runs/{runId}/cancel")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public MissionRunDto cancel(@PathVariable Long runId) {
        return runService.cancel(runId);
    }
}
