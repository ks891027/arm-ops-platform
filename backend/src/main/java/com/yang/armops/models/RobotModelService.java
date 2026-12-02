package com.yang.armops.models;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yang.armops.audit.AuditService;
import com.yang.armops.auth.CurrentUser;
import com.yang.armops.common.ConflictException;
import com.yang.armops.common.NotFoundException;
import com.yang.armops.files.ObjectStore;
import com.yang.armops.missions.MissionRunRepository;
import com.yang.armops.missions.MissionStatus;
import com.yang.armops.robots.RobotRepository;
import com.yang.armops.scenes.SceneBundle;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Upload, validation and storage of robot models (URDF packages).
 *
 * <p>Upload flow: files stream into object storage while the zip is read;
 * then the URDF is parsed, mesh paths are resolved and normalised, and the
 * model row is written in one short transaction. If anything fails, the
 * stored files are removed again (same compensation idea as attachments).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RobotModelService {
    private final RobotModelRepository repository;
    private final RobotRepository robotRepository;
    private final MissionRunRepository runRepository;
    private final ObjectStore objectStore;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final TransactionTemplate transaction;

    // ------------------------------------------------------------------ upload

    public RobotModelDto upload(String name, MultipartFile file) {
        try (var in = file.getInputStream()) {
            return upload(name, file.getOriginalFilename(), in);
        } catch (IOException ex) {
            throw new InvalidModelException("Could not read the upload: " + ex.getMessage());
        }
    }

    /** Same as an upload, from any stream (used to import the open-source sample arms). */
    public RobotModelDto upload(String name, String filename, InputStream in) {
        if (name == null || name.isBlank() || name.length() > 100) {
            throw new IllegalArgumentException("Name is required (max 100 characters)");
        }
        if (repository.existsByName(name)) {
            throw new ConflictException("A model named " + name + " already exists");
        }
        var prefix = "models/" + UUID.randomUUID() + "/";
        try {
            var contents = ModelPackageReader.read(filename, in,
                    (path, content, size) -> objectStore.put(prefix + "files/" + path, content, size, contentType(path)));
            var model = build(name, prefix, contents);
            transaction.executeWithoutResult(status -> {
                repository.saveAndFlush(model);
                auditService.record("MODEL_UPLOADED", "robot_model", model.getId(),
                        model.getRobotName() + " (" + model.getFileCount() + " files)");
            });
            return toDto(model);
        } catch (IOException ex) {
            objectStore.removePrefix(prefix);
            throw new InvalidModelException("Could not read the upload: " + ex.getMessage());
        } catch (RuntimeException ex) {
            objectStore.removePrefix(prefix);
            throw ex;
        }
    }

    private RobotModel build(String name, String prefix, ModelPackageReader.Contents contents) {
        var settings = ModelPackageReader.robotYaml(contents);
        var urdfPaths = contents.urdfPaths();
        if (urdfPaths.isEmpty()) {
            throw new InvalidModelException(contents.hasXacro()
                    ? "Only .xacro files found. Convert first: ros2 run xacro xacro robot.urdf.xacro > robot.urdf"
                    : "No .urdf file in the package");
        }
        var urdfPath = settings.get("urdf") instanceof String wanted
                ? urdfPaths.stream().filter(p -> p.equals(wanted) || p.endsWith("/" + wanted)).findFirst()
                    .orElseThrow(() -> new InvalidModelException("robot.yaml names " + wanted + " but it is not in the package"))
                : urdfPaths.get(0);
        var warnings = new ArrayList<String>();
        if (urdfPaths.size() > 1 && !(settings.get("urdf") instanceof String)) {
            warnings.add("Several URDF files found, using " + urdfPath + " (set urdf: in robot.yaml to choose)");
        }

        // resolve every mesh to a file in the package; drop geometry we cannot find
        var paths = contents.files().keySet();
        var missing = new LinkedHashSet<String>();
        var unsupported = new LinkedHashSet<String>();
        var used = new LinkedHashSet<String>();
        var urdf = UrdfParser.rewriteMeshes(contents.textFiles().get(urdfPath), filename -> {
            var resolved = ModelPackageReader.resolveMesh(filename, urdfPath, paths);
            if (resolved == null) {
                missing.add(filename);
                return null;
            }
            var extension = resolved.substring(resolved.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if (!ModelPackageReader.MESH_FORMATS.contains(extension)) {
                unsupported.add(resolved);
            }
            used.add(resolved);
            return resolved;
        });
        missing.forEach(m -> warnings.add("Mesh not found, geometry removed: " + m));
        unsupported.forEach(m -> warnings.add("Mesh format not supported (use STL, DAE or OBJ): " + m));

        var structure = UrdfParser.parse(urdf);
        var params = paramsFrom(settings, structure);
        var arm = params.validateAgainst(structure);
        for (var link : structure.links()) {
            // frames (world, flange, tool0...) have no geometry at all: that is normal
            if (link.hasVisual() && !link.hasCollision()) {
                warnings.add("Link " + link.name() + " has a visual mesh but no collision geometry; collisions with it are not checked");
            }
        }
        for (var joint : structure.joints()) {
            if (joint.mimic()) {
                warnings.add("Mimic joint " + joint.name() + " is not simulated");
            }
        }
        for (var joint : arm) {
            if (joint.velocity() == null || joint.velocity() <= 0) {
                warnings.add("Joint " + joint.name() + " has no velocity limit; 1.0 is used");
            }
        }

        var model = new RobotModel();
        model.setName(name);
        model.setRobotName(structure.robotName());
        model.setStorageKey(prefix);
        model.setUrdfPath(urdfPath);
        model.setUrdf(urdf);
        model.setStructure(json(structure));
        model.setParams(json(params));
        model.setWarnings(json(warnings));
        model.setFileCount(used.size());
        model.setSizeBytes(used.stream().mapToLong(p -> contents.files().get(p)).sum());
        model.setCreatedBy(CurrentUser.id());
        model.setUpdatedAt(Instant.now());
        // files nobody references are not needed, except images: DAE meshes load their textures
        paths.stream().filter(p -> !used.contains(p) && !p.matches("(?i).*\\.(png|jpe?g|bmp|tga)$"))
                .forEach(p -> objectStore.remove(prefix + "files/" + p));
        return model;
    }

    /** robot.yaml (snake_case) -> SimParams, defaults for everything missing. */
    private SimParams paramsFrom(Map<String, Object> s, UrdfStructure structure) {
        var d = SimParams.defaults(structure);
        var base = s.get("base_link") instanceof String b ? b : d.baseLink();
        var tip = s.get("tip_link") instanceof String t ? t : (base.equals(d.baseLink()) ? d.tipLink() : structure.guessTip(base));
        var allowed = new ArrayList<List<String>>();
        if (s.get("allowed_collisions") instanceof List<?> pairs) {
            for (var pair : pairs) {
                if (pair instanceof List<?> p && p.size() == 2) {
                    allowed.add(List.of(String.valueOf(p.get(0)), String.valueOf(p.get(1))));
                }
            }
        }
        return new SimParams(base, tip,
                s.containsKey("tcp_offset") ? numbers(s.get("tcp_offset")) : d.tcpOffset(),
                s.containsKey("home_pose") ? numbers(s.get("home_pose")) : null,
                s.get("max_acceleration") instanceof Number n ? n.doubleValue() : d.maxAcceleration(),
                allowed);
    }

    private static List<Double> numbers(Object value) {
        if (!(value instanceof List<?> list)) {
            throw new InvalidModelException("robot.yaml: expected a list of numbers, got " + value);
        }
        return list.stream().map(v -> {
            if (v instanceof Number n) {
                return n.doubleValue();
            }
            throw new InvalidModelException("robot.yaml: not a number: " + v);
        }).toList();
    }

    // ------------------------------------------------------------------ queries and edits

    @Transactional(readOnly = true)
    public List<RobotModelDto> list() {
        return repository.findAll(Sort.by("name")).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public RobotModelDto get(Long id) {
        return toDto(find(id));
    }

    @Transactional(readOnly = true)
    public String urdf(Long id) {
        return find(id).getUrdf();
    }

    @Transactional
    public RobotModelDto updateParams(Long id, SimParams params) {
        var model = find(id);
        params.validateAgainst(structure(model));
        model.setParams(json(params));
        model.setUpdatedAt(Instant.now());
        auditService.record("MODEL_PARAMS_CHANGED", "robot_model", id, json(params));
        return toDto(model);
    }

    @Transactional
    public void delete(Long id) {
        var model = find(id);
        robotRepository.findByModelId(id).ifPresent(robot -> {
            if (runRepository.existsByRobotIdAndStatusIn(robot.getId(), EnumSet.of(MissionStatus.QUEUED, MissionStatus.RUNNING))) {
                throw new ConflictException(model.getName() + " is running a task; cancel it first");
            }
            // keep the robot row for the run history, detached from the model
            robot.setModelId(null);
            robot.setEnabled(false);
            robot.setBaseUrl(null);
            robotRepository.saveAndFlush(robot);
        });
        repository.delete(model);
        auditService.record("MODEL_DELETED", "robot_model", id, model.getName());
        objectStore.removePrefixAfterCommit(model.getStorageKey());
    }

    /** A file of the package, for the browser's 3D viewer. */
    public InputStream file(Long id, String path) {
        var model = transaction.execute(status -> find(id));
        var clean = ModelPackageReader.normalize(path);
        if (clean == null || clean.isEmpty()) {
            throw new NotFoundException("No such file");
        }
        var stream = objectStore.get(model.getStorageKey() + "files/" + clean);
        if (stream == null) {
            throw new NotFoundException("No such file: " + clean);
        }
        return stream;
    }

    /**
     * The zip the simulation runtime loads: armops-model.json (params + scene),
     * model.urdf (normalised), every mesh the URDF uses, and the scene's meshes
     * under scene/.
     */
    public byte[] runtimeBundle(Long id, SceneBundle scene) {
        var model = transaction.execute(status -> find(id));
        var params = new LinkedHashMap<String, Object>(objectMapper.convertValue(params(model), new TypeReference<Map<String, Object>>() {}));
        params.put("name", model.getName());
        params.put("modelId", model.getId());
        var sceneJson = objectMapper.convertValue(scene.data(), new TypeReference<Map<String, Object>>() {});
        var objects = scene.data().objects().stream().map(o -> {
            var object = objectMapper.convertValue(o, new TypeReference<Map<String, Object>>() {});
            if (o.mesh() != null) {
                object.put("mesh", "scene/" + o.mesh());
            }
            return object;
        }).toList();
        sceneJson.put("objects", objects);
        sceneJson.put("name", scene.name());
        params.put("scene", sceneJson);
        var meshes = new LinkedHashSet<String>();
        structure(model).links().forEach(link -> meshes.addAll(link.meshes()));
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("armops-model.json"));
            zip.write(objectMapper.writeValueAsBytes(params));
            zip.putNextEntry(new ZipEntry("model.urdf"));
            zip.write(model.getUrdf().getBytes(StandardCharsets.UTF_8));
            for (var mesh : meshes) {
                var bytes = objectStore.getBytes(model.getStorageKey() + "files/" + mesh);
                if (bytes == null) {
                    throw new NotFoundException("Mesh " + mesh + " is missing in storage");
                }
                zip.putNextEntry(new ZipEntry(mesh));
                zip.write(bytes);
            }
            for (var file : scene.files().entrySet()) {
                zip.putNextEntry(new ZipEntry("scene/" + file.getKey()));
                zip.write(file.getValue());
            }
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ helpers

    public RobotModel find(Long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Robot model " + id + " not found"));
    }

    public SimParams params(RobotModel model) {
        return read(model.getParams(), SimParams.class);
    }

    public UrdfStructure structure(RobotModel model) {
        return read(model.getStructure(), UrdfStructure.class);
    }

    RobotModelDto toDto(RobotModel model) {
        var structure = structure(model);
        var params = params(model);
        List<RobotModelDto.ArmJoint> arm;
        try {
            arm = structure.armJoints(params.baseLink(), params.tipLink()).stream().map(RobotModelDto.ArmJoint::from).toList();
        } catch (InvalidModelException ex) {
            arm = List.of();
        }
        return new RobotModelDto(model.getId(), model.getName(), model.getRobotName(), model.getUrdfPath(),
                model.getFileCount(), model.getSizeBytes(), read(model.getWarnings(), new TypeReference<List<String>>() {}),
                params, arm, structure, model.getCreatedAt(), model.getUpdatedAt());
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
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

    static String contentType(String path) {
        var lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".stl")) return "model/stl";
        if (lower.endsWith(".dae")) return "model/vnd.collada+xml";
        if (lower.endsWith(".obj")) return "model/obj";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        return "application/octet-stream";
    }
}
