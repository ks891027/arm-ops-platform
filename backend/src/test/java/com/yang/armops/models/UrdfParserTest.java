package com.yang.armops.models;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UrdfParserTest {
    static final String ARM = """
            <robot name="mini">
              <link name="world"/>
              <link name="base"><collision><geometry><mesh filename="package://mini_description/meshes/base.stl"/></geometry></collision></link>
              <link name="l1"/><link name="flange"/><link name="tool0"/><link name="finger_a"/><link name="finger_b"/>
              <joint name="fix" type="fixed"><parent link="world"/><child link="base"/></joint>
              <joint name="j1" type="revolute"><parent link="base"/><child link="l1"/><limit lower="-3" upper="3" velocity="2"/></joint>
              <joint name="j2" type="continuous"><parent link="l1"/><child link="flange"/></joint>
              <joint name="t" type="fixed"><parent link="flange"/><child link="tool0"/></joint>
              <joint name="fa" type="prismatic"><parent link="tool0"/><child link="finger_a"/><limit lower="0" upper="0.04" velocity="0.1"/></joint>
              <joint name="fb" type="prismatic"><parent link="tool0"/><child link="finger_b"/><limit lower="0" upper="0.04" velocity="0.1"/></joint>
            </robot>""";

    @Test
    void readsLinksJointsAndMeshes() {
        var urdf = UrdfParser.parse(ARM);
        assertThat(urdf.robotName()).isEqualTo("mini");
        assertThat(urdf.rootLink()).isEqualTo("world");
        assertThat(urdf.links().get(1).meshes()).containsExactly("package://mini_description/meshes/base.stl");
        assertThat(urdf.armJoints("world", "tool0")).extracting(UrdfStructure.Joint::name).containsExactly("j1", "j2");
    }

    @Test
    void tipGuessStopsAtTheGripper() {
        assertThat(UrdfParser.parse(ARM).guessTip("world")).isEqualTo("tool0");
    }

    @Test
    void tipGuessStopsAtAMimicGripperToo() {
        var mimic = ARM.replace("<joint name=\"fb\" type=\"prismatic\"><parent link=\"tool0\"/><child link=\"finger_b\"/><limit lower=\"0\" upper=\"0.04\" velocity=\"0.1\"/>",
                "<joint name=\"fb\" type=\"prismatic\"><parent link=\"tool0\"/><child link=\"finger_b\"/><limit lower=\"0\" upper=\"0.04\" velocity=\"0.1\"/><mimic joint=\"fa\"/>");
        assertThat(mimic).contains("<mimic");
        assertThat(UrdfParser.parse(mimic).guessTip("world")).isEqualTo("tool0");
    }

    @Test
    void doctypeIsRefusedSoXxeIsImpossible() {
        var xxe = "<?xml version=\"1.0\"?><!DOCTYPE robot [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><robot name=\"&x;\"><link name=\"a\"/></robot>";
        assertThatThrownBy(() -> UrdfParser.parse(xxe)).isInstanceOf(InvalidModelException.class)
                .hasMessageContaining("not valid XML");
    }

    @Test
    void brokenTreesAreRejected() {
        assertThatThrownBy(() -> UrdfParser.parse("<robot name=\"r\"><link name=\"a\"/><link name=\"b\"/></robot>"))
                .hasMessageContaining("exactly one root");
        assertThatThrownBy(() -> UrdfParser.parse("""
                <robot name="r"><link name="a"/><link name="b"/>
                <joint name="j" type="revolute"><parent link="a"/><child link="b"/></joint></robot>"""))
                .hasMessageContaining("needs <limit");
        assertThatThrownBy(() -> UrdfParser.parse("<urdf/>")).hasMessageContaining("<robot>");
    }

    @Test
    void aLoopDetachedFromTheRootIsRejected() {
        assertThatThrownBy(() -> UrdfParser.parse("""
                <robot name="r"><link name="r"/><link name="t"/><link name="a"/><link name="b"/>
                <joint name="rt" type="fixed"><parent link="r"/><child link="t"/></joint>
                <joint name="ab" type="fixed"><parent link="a"/><child link="b"/></joint>
                <joint name="ba" type="fixed"><parent link="b"/><child link="a"/></joint></robot>"""))
                .isInstanceOf(InvalidModelException.class)
                .hasMessageContaining("not connected to the root link r");
    }

    @Test
    void meshesCanBeRewrittenOrDropped() {
        var rewritten = UrdfParser.rewriteMeshes(ARM, f -> "meshes/base.stl");
        assertThat(rewritten).contains("filename=\"meshes/base.stl\"");
        var dropped = UrdfParser.parse(UrdfParser.rewriteMeshes(ARM, f -> null));
        assertThat(dropped.links().get(1).hasCollision()).isFalse();
    }
}
