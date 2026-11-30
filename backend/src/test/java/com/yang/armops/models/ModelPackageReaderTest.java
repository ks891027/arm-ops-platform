package com.yang.armops.models;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelPackageReaderTest {
    static byte[] zip(Map<String, String> files) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            for (var e : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return out.toByteArray();
    }

    private static ModelPackageReader.Contents read(String name, byte[] data, Map<String, Long> sink) throws IOException {
        return ModelPackageReader.read(name, new ByteArrayInputStream(data), (p, c, s) -> sink.put(p, s));
    }

    @Test
    void separatesTextFilesFromMeshes() throws Exception {
        var sink = new HashMap<String, Long>();
        var contents = read("arm.zip", zip(Map.of(
                "arm/urdf/arm.urdf", "<robot name=\"a\"><link name=\"x\"/></robot>",
                "arm/robot.yaml", "base_link: x\nhome_pose: [0, 1]\n",
                "arm/meshes/base.stl", "solid",
                "__MACOSX/arm/._base.stl", "junk")), sink);
        assertThat(contents.urdfPaths()).containsExactly("arm/urdf/arm.urdf");
        assertThat(sink).containsOnlyKeys("arm/meshes/base.stl");
        assertThat(ModelPackageReader.robotYaml(contents)).containsEntry("base_link", "x");
    }

    @Test
    void zipSlipIsRejected() {
        assertThatThrownBy(() -> read("evil.zip", zip(Map.of("../../etc/cron.d/x", "boom")), new HashMap<>()))
                .isInstanceOf(InvalidModelException.class).hasMessageContaining("Unsafe path");
        assertThatThrownBy(() -> read("evil.zip", zip(Map.of("/abs/file.stl", "x")), new HashMap<>()))
                .hasMessageContaining("Unsafe path");
    }

    @Test
    void onlyZipOrUrdfIsAccepted() {
        assertThatThrownBy(() -> read("arm.rar", new byte[0], new HashMap<>())).hasMessageContaining(".zip");
    }

    @Test
    void xacroOnlyPackagesAreDetected() throws Exception {
        var contents = read("arm.zip", zip(Map.of("arm.urdf.xacro", "<robot/>")), new HashMap<>());
        assertThat(contents.urdfPaths()).isEmpty();
        assertThat(contents.hasXacro()).isTrue();
    }

    @Test
    void resolvesTheUsualMeshPathStyles() {
        var paths = Set.of("ur_description/meshes/ur5e/visual/base.dae", "pkg/urdf/robot.urdf", "pkg/meshes/link1.stl");
        assertThat(ModelPackageReader.resolveMesh("package://ur_description/meshes/ur5e/visual/base.dae", "x.urdf", paths))
                .isEqualTo("ur_description/meshes/ur5e/visual/base.dae");
        // package name differs from the folder name in the zip
        assertThat(ModelPackageReader.resolveMesh("package://renamed_pkg/meshes/link1.stl", "x.urdf", paths))
                .isEqualTo("pkg/meshes/link1.stl");
        assertThat(ModelPackageReader.resolveMesh("../meshes/link1.stl", "pkg/urdf/robot.urdf", paths))
                .isEqualTo("pkg/meshes/link1.stl");
        assertThat(ModelPackageReader.resolveMesh("file:///home/someone/ws/src/pkg/meshes/link1.stl", "x.urdf", paths))
                .isEqualTo("pkg/meshes/link1.stl");
        assertThat(ModelPackageReader.resolveMesh("package://x/meshes/missing.stl", "x.urdf", paths)).isNull();
    }
}
