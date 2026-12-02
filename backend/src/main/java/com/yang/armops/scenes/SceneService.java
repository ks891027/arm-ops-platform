package com.yang.armops.scenes;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.files.ObjectStore;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Scenes: the environment simulated arms work in. Objects are primitives
 * (box, cylinder, sphere) or meshes uploaded to the scene (e.g. a workcell
 * exported from CAD). Mesh files live in object storage under the scene's prefix.
 */
@Service
@RequiredArgsConstructor
public class SceneService {
    static final long MAX_MESH_BYTES = 100L * 1024 * 1024;
    private static final Pattern MESH_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}\\.(stl|obj|dae)",
            Pattern.CASE_INSENSITIVE);

    private final SceneRepository repository;
    private final ObjectStore objectStore;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final TransactionTemplate transaction;

    @Transactional(readOnly = true)
    public List<SceneDto> list() {
        return repository.findAll(Sort.by("name")).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public SceneDto get(Long id) {
        return toDto(find(id));
    }

    @Transactional
    public SceneDto create(SaveSceneRequest request) {
        if (repository.existsByName(request.name())) {
            throw new ConflictException("A scene named " + request.name() + " already exists");
        }
        var data = request.data() == null ? SceneData.empty() : request.data();
        validate(data, List.of());
        var scene = new Scene();
        scene.setName(request.name().trim());
        scene.setDescription(request.description());
        scene.setData(json(data));
        scene.setFiles("[]");
        scene.setStorageKey("scenes/" + UUID.randomUUID() + "/");
        scene.setCreatedBy(CurrentUser.id());
        scene.setUpdatedAt(Instant.now());
        repository.saveAndFlush(scene);
        auditService.record("SCENE_CREATED", "scene", scene.getId(), scene.getName());
        return toDto(scene);
    }

    @Transactional
    public SceneDto update(Long id, SaveSceneRequest request) {
        var scene = find(id);
        if (repository.existsByNameAndIdNot(request.name(), id)) {
            throw new ConflictException("A scene named " + request.name() + " already exists");
        }
        var data = request.data() == null ? data(scene) : request.data();
        validate(data, files(scene));
        scene.setName(request.name().trim());
        scene.setDescription(request.description());
        scene.setData(json(data));
        scene.setUpdatedAt(Instant.now());
        auditService.record("SCENE_CHANGED", "scene", id, scene.getName());
        return toDto(scene);
    }

    @Transactional
    public void delete(Long id) {
        var scene = find(id);
        repository.delete(scene);
        repository.flush();
        auditService.record("SCENE_DELETED", "scene", id, scene.getName());
        objectStore.removePrefixAfterCommit(scene.getStorageKey());
    }

    /** Adds (or replaces) a mesh file; the upload streams to object storage outside any transaction. */
    public SceneDto uploadFile(Long id, MultipartFile file) {
        var scene = transaction.execute(s -> find(id));
        var name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().replaceAll(".*[/\\\\]", "");
        if (!MESH_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Mesh files must be .stl, .obj or .dae, named with letters, digits, . _ -");
        }
        if (file.getSize() > MAX_MESH_BYTES) {
            throw new IllegalArgumentException("Mesh files can be at most " + MAX_MESH_BYTES / 1024 / 1024 + " MB");
        }
        var key = scene.getStorageKey() + "files/" + name;
        boolean replacing = files(scene).stream().anyMatch(f -> f.name().equals(name));
        try (InputStream in = file.getInputStream()) {
            objectStore.put(key, in, file.getSize(), contentType(name));
        } catch (IOException ex) {
            throw new IllegalArgumentException("Could not read the upload: " + ex.getMessage());
        }
        try {
            return recordFile(id, name, file.getSize());
        } catch (RuntimeException ex) {
            if (!replacing) {
                objectStore.remove(key);   // nothing refers to the new object, so do not leave it behind
            }
            throw ex;
        }
    }

    private SceneDto recordFile(Long id, String name, long size) {
        return transaction.execute(s -> {
            var current = find(id);
            var files = new ArrayList<>(files(current).stream().filter(f -> !f.name().equals(name)).toList());
            files.add(new SceneDto.SceneFile(name, size));
            current.setFiles(json(files));
            current.setUpdatedAt(Instant.now());
            auditService.record("SCENE_FILE_UPLOADED", "scene", id, name + " (" + size + " bytes)");
            return toDto(current);
        });
    }

    @Transactional
    public SceneDto deleteFile(Long id, String name) {
        var scene = find(id);
        var files = files(scene);
        if (files.stream().noneMatch(f -> f.name().equals(name))) {
            throw new NotFoundException("No file " + name + " in scene " + scene.getName());
        }
        if (data(scene).objects().stream().anyMatch(o -> name.equals(o.mesh()))) {
            throw new ConflictException(name + " is used by an object of the scene; remove that object first");
        }
        scene.setFiles(json(files.stream().filter(f -> !f.name().equals(name)).toList()));
        scene.setUpdatedAt(Instant.now());
        objectStore.removeAfterCommit(scene.getStorageKey() + "files/" + name);
        auditService.record("SCENE_FILE_DELETED", "scene", id, name);
        return toDto(scene);
    }

    public InputStream file(Long id, String name) {
        var scene = transaction.execute(s -> find(id));
        if (files(scene).stream().noneMatch(f -> f.name().equals(name))) {
            throw new NotFoundException("No file " + name + " in scene " + scene.getName());
        }
        var stream = objectStore.get(scene.getStorageKey() + "files/" + name);
        if (stream == null) {
            throw new NotFoundException("File " + name + " is missing in storage");
        }
        return stream;
    }

    /** Contents and mesh files for the simulation runtime; {@link SceneBundle#none()} when id is null. */
    public SceneBundle bundle(Long id) {
        if (id == null) {
            return SceneBundle.none();
        }
        var scene = transaction.execute(s -> repository.findById(id).orElse(null));
        if (scene == null) {
            return SceneBundle.none(); // deleted meanwhile: fall back to the floor only
        }
        var data = data(scene);
        var files = new LinkedHashMap<String, byte[]>();
        for (var object : data.objects()) {
            if ("mesh".equals(object.shape()) && !files.containsKey(object.mesh())) {
                var bytes = objectStore.getBytes(scene.getStorageKey() + "files/" + object.mesh());
                if (bytes == null) {
                    throw new NotFoundException("Mesh " + object.mesh() + " of scene " + scene.getName() + " is missing");
                }
                files.put(object.mesh(), bytes);
            }
        }
        return new SceneBundle(scene.getId(), scene.getName(), data, files);
    }

    public Scene find(Long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Scene " + id + " not found"));
    }

    // ------------------------------------------------------------------ helpers

    /** Checks Bean Validation cannot express: sizes per shape, meshes that exist. */
    static void validate(SceneData data, List<SceneDto.SceneFile> files) {
        for (int i = 0; i < data.objects().size(); i++) {
            var object = data.objects().get(i);
            var label = object.name() == null || object.name().isBlank() ? "Object " + (i + 1) : object.name();
            if ("mesh".equals(object.shape())) {
                if (object.mesh() == null || files.stream().noneMatch(f -> f.name().equals(object.mesh()))) {
                    throw new IllegalArgumentException(label + ": upload the mesh file to the scene first");
                }
            } else if (object.size() == null || object.size().size() != object.expectedSizeValues()) {
                throw new IllegalArgumentException(label + ": a " + object.shape() + " needs "
                        + object.expectedSizeValues() + " size value(s)");
            }
        }
    }

    SceneData data(Scene scene) {
        return read(scene.getData(), new TypeReference<>() {});
    }

    List<SceneDto.SceneFile> files(Scene scene) {
        return read(scene.getFiles(), new TypeReference<>() {});
    }

    SceneDto toDto(Scene scene) {
        return new SceneDto(scene.getId(), scene.getName(), scene.getDescription(), data(scene), files(scene),
                scene.getCreatedAt(), scene.getUpdatedAt());
    }

    static String contentType(String name) {
        var lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".stl")) return "model/stl";
        if (lower.endsWith(".dae")) return "model/vnd.collada+xml";
        if (lower.endsWith(".obj")) return "model/obj";
        return "application/octet-stream";
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private <T> T read(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
