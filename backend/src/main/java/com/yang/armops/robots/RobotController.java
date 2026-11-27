package com.yang.armops.robots;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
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

    @PutMapping("/{id}/enabled")
    @PreAuthorize("hasRole('ADMIN')")
    public RobotDto setEnabled(@PathVariable Long id, @RequestParam boolean value) {
        return robotService.setEnabled(id, value);
    }
}
