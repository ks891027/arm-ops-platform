package com.yang.armops.models;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipInputStream;

/**
 * Reads an uploaded robot package: a .zip with a URDF and its meshes (and an
 * optional robot.yaml), or a lone .urdf. Large files are handed to a sink as
 * they are read, so the package is never held in memory as a whole.
 */
public final class ModelPackageReader {
    public static final Set<String> MESH_FORMATS = Set.of("stl", "dae", "obj");
    static final int MAX_ENTRIES = 3000;
    static final long MAX_TOTAL_BYTES = 500L * 1024 * 1024;
    static final long MAX_FILE_BYTES = 200L * 1024 * 1024;

    /** Receives every file of the package except the URDF/YAML text files. */
    public interface FileSink {
        void accept(String path, InputStream content, long size) throws IOException;
    }

    /** What was found in the package. */
    public record Contents(Map<String, String> textFiles, Map<String, Long> files) {
        public List<String> urdfPaths() {
            return textFiles.keySet().stream().filter(p -> p.toLowerCase(Locale.ROOT).endsWith(".urdf"))
                    .sorted().toList();
        }

        public boolean hasXacro() {
            return textFiles.keySet().stream().anyMatch(p -> p.toLowerCase(Locale.ROOT).endsWith(".xacro"))
                    || files.keySet().stream().anyMatch(p -> p.toLowerCase(Locale.ROOT).endsWith(".xacro"));
        }
    }

    private ModelPackageReader() {
    }

    public static Contents read(String filename, InputStream input, FileSink sink) throws IOException {
        var text = new LinkedHashMap<String, String>();
        var files = new LinkedHashMap<String, Long>();
        var lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".urdf")) {
            text.put(safePath(filename.replace('\\', '/').substring(filename.replace('\\', '/').lastIndexOf('/') + 1)),
                    new String(readLimited(input, MAX_FILE_BYTES), StandardCharsets.UTF_8));
            return new Contents(text, files);
        }
        if (!lower.endsWith(".zip")) {
            throw new InvalidModelException("Upload a .zip (URDF + meshes) or a single .urdf file");
        }

        long total = 0;
        int count = 0;
        try (var zip = new ZipInputStream(input)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.isDirectory()) {
                    continue;
                }
                var path = safePath(entry.getName());
                if (path.startsWith("__MACOSX/") || path.substring(path.lastIndexOf('/') + 1).startsWith(".")) {
                    continue;
                }
                if (++count > MAX_ENTRIES) {
                    throw new InvalidModelException("The package has more than " + MAX_ENTRIES + " files");
                }
                // the real size is counted while reading: zip headers can lie (zip bombs)
                var data = readLimited(zip, MAX_FILE_BYTES);
                total += data.length;
                if (total > MAX_TOTAL_BYTES) {
                    throw new InvalidModelException("The package expands to more than 500 MB");
                }
                if (isText(path)) {
                    text.put(path, new String(data, StandardCharsets.UTF_8));
                } else {
                    sink.accept(path, new java.io.ByteArrayInputStream(data), data.length);
                    files.put(path, (long) data.length);
                }
            }
        }
        return new Contents(text, files);
    }

    /** Settings from robot.yaml (snake_case keys), or an empty map. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> robotYaml(Contents contents) {
        var yaml = contents.textFiles().entrySet().stream()
                .filter(e -> e.getKey().equals("robot.yaml") || e.getKey().endsWith("/robot.yaml"))
                .min(Comparator.comparingInt(e -> e.getKey().length()))
                .map(Map.Entry::getValue).orElse(null);
        if (yaml == null) {
            return Map.of();
        }
        try {
            var loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
            return loaded instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
        } catch (RuntimeException ex) {
            throw new InvalidModelException("robot.yaml is not valid YAML: " + ex.getMessage());
        }
    }

    /**
     * Finds the package file a URDF mesh filename refers to.
     * <ul>
     *   <li>{@code package://pkg/meshes/a.stl}: a file ending in pkg/meshes/a.stl, else meshes/a.stl</li>
     *   <li>relative {@code ../meshes/a.stl}: resolved against the URDF's folder</li>
     *   <li>{@code file:///abs/...} or absolute: the longest path suffix that exists</li>
     * </ul>
     * Returns null when nothing matches.
     */
    public static String resolveMesh(String filename, String urdfPath, Set<String> paths) {
        if (filename == null || filename.isBlank()) {
            return null;
        }
        var name = filename.replace('\\', '/');
        if (name.startsWith("package://")) {
            var withPackage = name.substring("package://".length());
            var slash = withPackage.indexOf('/');
            var withoutPackage = slash < 0 ? withPackage : withPackage.substring(slash + 1);
            var found = bySuffix(withPackage, paths);
            return found != null ? found : bySuffix(withoutPackage, paths);
        }
        if (name.startsWith("file://")) {
            name = name.substring("file://".length());
        }
        if (!name.startsWith("/")) {
            var folder = urdfPath.contains("/") ? urdfPath.substring(0, urdfPath.lastIndexOf('/') + 1) : "";
            var relative = normalize(folder + name);
            if (relative != null && paths.contains(relative)) {
                return relative;
            }
        }
        var segments = name.replaceAll("^/+", "").split("/");
        for (int k = segments.length; k >= 1; k--) {
            var suffix = String.join("/", List.of(segments).subList(segments.length - k, segments.length));
            var found = bySuffix(suffix, paths);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static String bySuffix(String suffix, Set<String> paths) {
        return paths.stream()
                .filter(p -> p.equals(suffix) || p.endsWith("/" + suffix))
                .min(Comparator.comparingInt(String::length))
                .orElse(null);
    }

    /** Collapses "." and ".."; null if it escapes the package root. */
    static String normalize(String path) {
        var out = new ArrayList<String>();
        for (var part : path.split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                if (out.isEmpty()) {
                    return null;
                }
                out.remove(out.size() - 1);
            } else {
                out.add(part);
            }
        }
        return String.join("/", out);
    }

    /** Rejects zip-slip names (absolute, drive letters, any "..") and returns a clean relative path. */
    static String safePath(String name) {
        var path = name.replace('\\', '/');
        if (path.startsWith("/") || path.matches("^[A-Za-z]:.*") || List.of(path.split("/")).contains("..")) {
            throw new InvalidModelException("Unsafe path in package: " + name);
        }
        var normalized = normalize(path);
        if (normalized == null || normalized.isEmpty()) {
            throw new InvalidModelException("Unsafe path in package: " + name);
        }
        return normalized;
    }

    private static boolean isText(String path) {
        var lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".urdf") || lower.endsWith(".xacro") || lower.endsWith(".yaml") || lower.endsWith(".yml");
    }

    private static byte[] readLimited(InputStream in, long limit) throws IOException {
        var data = in.readNBytes((int) Math.min(limit + 1, Integer.MAX_VALUE - 8));
        if (data.length > limit) {
            throw new InvalidModelException("A file in the package is larger than " + (limit / 1024 / 1024) + " MB");
        }
        return data;
    }
}
