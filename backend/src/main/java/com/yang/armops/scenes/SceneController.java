package com.yang.armops.scenes;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/scenes")
@RequiredArgsConstructor
@Tag(name = "Scenes")
public class SceneController {
    private final SceneService sceneService;

    @GetMapping
    @PreAuthorize("hasRole('VIEWER')")
    public List<SceneDto> list() {
        return sceneService.list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('VIEWER')")
    public SceneDto get(@PathVariable Long id) {
        return sceneService.get(id);
    }

    @PostMapping
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.CREATED)
    public SceneDto create(@Valid @RequestBody SaveSceneRequest request) {
        return sceneService.create(request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('OPERATOR')")
    public SceneDto update(@PathVariable Long id, @Valid @RequestBody SaveSceneRequest request) {
        return sceneService.update(id, request);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('OPERATOR')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        sceneService.delete(id);
    }

    @PostMapping(value = "/{id}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasRole('OPERATOR')")
    @Operation(summary = "Upload a mesh (STL, OBJ, DAE) to use as a scene object")
    public SceneDto uploadFile(@PathVariable Long id, @RequestParam("file") MultipartFile file) {
        return sceneService.uploadFile(id, file);
    }

    @DeleteMapping("/{id}/files/{name:.+}")
    @PreAuthorize("hasRole('OPERATOR')")
    public SceneDto deleteFile(@PathVariable Long id, @PathVariable String name) {
        return sceneService.deleteFile(id, name);
    }

    @GetMapping("/{id}/files/{name:.+}")
    @PreAuthorize("hasRole('VIEWER')")
    public ResponseEntity<InputStreamResource> file(@PathVariable Long id, @PathVariable String name) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(SceneService.contentType(name)))
                .header("Cache-Control", "private, max-age=600")
                .body(new InputStreamResource(sceneService.file(id, name)));
    }
}
