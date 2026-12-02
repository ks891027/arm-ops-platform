package com.yang.armops.models;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Reads a URDF into {@link UrdfStructure} and rewrites mesh paths.
 *
 * <p>Security: the parser refuses DOCTYPE declarations, so an uploaded file
 * cannot use XML external entities (XXE) to read server files or call URLs.
 */
public final class UrdfParser {
    private static final Set<String> MOVABLE = Set.of("revolute", "continuous", "prismatic");

    private UrdfParser() {
    }

    public static UrdfStructure parse(String xml) {
        var root = document(xml).getDocumentElement();
        if (!"robot".equals(root.getTagName())) {
            throw new InvalidModelException("The URDF root element must be <robot>");
        }

        var links = new ArrayList<UrdfStructure.Link>();
        for (var link : children(root, "link")) {
            var meshes = new ArrayList<String>();
            for (var tag : List.of("visual", "collision")) {
                for (var part : children(link, tag)) {
                    for (var geometry : children(part, "geometry")) {
                        for (var mesh : children(geometry, "mesh")) {
                            meshes.add(mesh.getAttribute("filename"));
                        }
                    }
                }
            }
            links.add(new UrdfStructure.Link(link.getAttribute("name"),
                    !children(link, "visual").isEmpty(), !children(link, "collision").isEmpty(), meshes));
        }

        var joints = new ArrayList<UrdfStructure.Joint>();
        for (var joint : children(root, "joint")) {
            var parent = first(joint, "parent");
            var child = first(joint, "child");
            if (parent == null || child == null) {
                throw new InvalidModelException("Joint " + joint.getAttribute("name") + " needs <parent> and <child>");
            }
            var limit = first(joint, "limit");
            var mimic = first(joint, "mimic");
            joints.add(new UrdfStructure.Joint(
                    joint.getAttribute("name"),
                    joint.getAttribute("type"),
                    parent.getAttribute("link"),
                    child.getAttribute("link"),
                    number(limit, "lower"),
                    number(limit, "upper"),
                    number(limit, "velocity"),
                    mimic != null));
        }
        return validate(new UrdfStructure(root.getAttribute("name"), links, joints));
    }

    /** Returns the URDF with every mesh filename passed through {@code rewrite}; null removes that geometry. */
    public static String rewriteMeshes(String xml, UnaryOperator<String> rewrite) {
        var doc = document(xml);
        var meshes = doc.getElementsByTagName("mesh");
        var toRemove = new ArrayList<Element>();
        for (int i = 0; i < meshes.getLength(); i++) {
            var mesh = (Element) meshes.item(i);
            var replacement = rewrite.apply(mesh.getAttribute("filename"));
            if (replacement == null) {
                // <mesh> -> <geometry> -> <visual|collision>
                toRemove.add((Element) mesh.getParentNode().getParentNode());
            } else {
                mesh.setAttribute("filename", replacement);
            }
        }
        toRemove.forEach(element -> element.getParentNode().removeChild(element));
        return serialize(doc);
    }

    private static UrdfStructure validate(UrdfStructure urdf) {
        var names = new HashSet<String>();
        for (var link : urdf.links()) {
            if (!names.add(link.name())) {
                throw new InvalidModelException("Link " + link.name() + " is defined twice");
            }
        }
        var children = new HashSet<String>();
        for (var joint : urdf.joints()) {
            if (!names.contains(joint.parent()) || !names.contains(joint.child())) {
                throw new InvalidModelException("Joint " + joint.name() + " refers to a link that does not exist");
            }
            if (!children.add(joint.child())) {
                throw new InvalidModelException("Link " + joint.child() + " has two parent joints");
            }
            if (!Set.of("revolute", "continuous", "prismatic", "fixed", "floating", "planar").contains(joint.type())) {
                throw new InvalidModelException("Joint " + joint.name() + " has unknown type " + joint.type());
            }
            if (Set.of("revolute", "prismatic").contains(joint.type()) && !joint.mimic()
                    && (joint.lower() == null || joint.upper() == null)) {
                throw new InvalidModelException("Joint " + joint.name() + " needs <limit lower=... upper=...>");
            }
        }
        var root = urdf.rootLink(); // exactly one root
        // One root and one parent per link still allows a loop of joints detached from the
        // root (a -> b -> a). armJoints and guessTip would walk such a loop forever, so every
        // link must be reachable from the root, which together with one parent makes a tree.
        var below = new HashMap<String, List<String>>();
        for (var joint : urdf.joints()) {
            below.computeIfAbsent(joint.parent(), k -> new ArrayList<>()).add(joint.child());
        }
        var reached = new HashSet<String>(Set.of(root));
        var todo = new ArrayDeque<String>(List.of(root));
        while (!todo.isEmpty()) {
            for (var child : below.getOrDefault(todo.pop(), List.of())) {
                if (reached.add(child)) {
                    todo.push(child);
                }
            }
        }
        var detached = names.stream().filter(name -> !reached.contains(name)).sorted().toList();
        if (!detached.isEmpty()) {
            throw new InvalidModelException("Links " + detached + " are not connected to the root link " + root
                    + " (a loop of joints?)");
        }
        return urdf;
    }

    static boolean isMovable(UrdfStructure.Joint joint) {
        return MOVABLE.contains(joint.type()) && !joint.mimic();
    }

    // ------------------------------------------------------------------ XML helpers

    private static Document document(String xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);   // no XXE
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            return builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (SAXException e) {
            throw new InvalidModelException("The URDF is not valid XML: " + e.getMessage());
        } catch (ParserConfigurationException | IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String serialize(Document doc) {
        try {
            var transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            var writer = new StringWriter();
            transformer.transform(new DOMSource(doc), new StreamResult(writer));
            return writer.toString();
        } catch (TransformerException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Element> children(Element parent, String tag) {
        var result = new ArrayList<Element>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && e.getTagName().equals(tag)) {
                result.add(e);
            }
        }
        return result;
    }

    private static Element first(Element parent, String tag) {
        var all = children(parent, tag);
        return all.isEmpty() ? null : all.get(0);
    }

    private static Double number(Element element, String attribute) {
        if (element == null || !element.hasAttribute(attribute)) {
            return null;
        }
        try {
            return Double.parseDouble(element.getAttribute(attribute).trim());
        } catch (NumberFormatException e) {
            throw new InvalidModelException("Not a number: " + attribute + "=\"" + element.getAttribute(attribute) + "\"");
        }
    }

    static Map<String, UrdfStructure.Joint> byChild(UrdfStructure urdf) {
        var map = new LinkedHashMap<String, UrdfStructure.Joint>();
        urdf.joints().forEach(j -> map.put(j.child(), j));
        return map;
    }
}
