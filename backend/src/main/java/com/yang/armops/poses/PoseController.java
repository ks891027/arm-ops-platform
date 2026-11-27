package com.yang.armops.poses;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/poses")
@RequiredArgsConstructor
@Tag(name = "Poses")
public class PoseController {
    private final PoseService poseService;

    @GetMapping
    @PreAuthorize("hasRole('VIEWER')")
    public List<PoseDto> list() {
        return poseService.list();
    }

    @PostMapping
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.CREATED)
    public PoseDto create(@Valid @RequestBody CreatePoseRequest request) {
        return poseService.create(request);
    }

    @PostMapping("/teach")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.CREATED)
    public PoseDto teach(@Valid @RequestBody TeachPoseRequest request) {
        return poseService.teach(request);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        poseService.delete(id);
    }
}
