package com.yang.armops.comparisons;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/comparisons")
@RequiredArgsConstructor
@Tag(name = "Multi-arm comparisons")
public class ComparisonController {
    private final ComparisonService comparisonService;

    @PostMapping
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Run a mission on several arms in one scene, one arm after the other")
    public ComparisonDto start(@Valid @RequestBody StartComparisonRequest request) {
        return comparisonService.start(request);
    }

    @GetMapping
    @PreAuthorize("hasRole('VIEWER')")
    public List<ComparisonDto> list(@RequestParam(required = false) Long missionId) {
        return comparisonService.list(missionId);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('VIEWER')")
    public ComparisonDto get(@PathVariable Long id) {
        return comparisonService.get(id);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ComparisonDto cancel(@PathVariable Long id) {
        return comparisonService.cancel(id);
    }
}
