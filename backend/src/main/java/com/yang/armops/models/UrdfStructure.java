package com.yang.armops.models;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** What the UI and the validator need to know about a URDF. */
public record UrdfStructure(String robotName, List<Link> links, List<Joint> joints) {

    public record Link(String name, boolean hasVisual, boolean hasCollision, List<String> meshes) {
    }

    public record Joint(String name, String type, String parent, String child,
                        Double lower, Double upper, Double velocity, boolean mimic) {
        public boolean movable() {
            return UrdfParser.isMovable(this);
        }
    }

    public String rootLink() {
        var children = new HashSet<String>();
        joints.forEach(j -> children.add(j.child()));
        var roots = links.stream().map(Link::name).filter(name -> !children.contains(name)).toList();
        if (roots.size() != 1) {
            throw new InvalidModelException("The URDF must have exactly one root link, found " + roots);
        }
        return roots.get(0);
    }

    /** Movable joints from base down to tip, in order. */
    public List<Joint> armJoints(String base, String tip) {
        if (links.stream().noneMatch(l -> l.name().equals(base))) {
            throw new InvalidModelException("Base link " + base + " is not in the URDF");
        }
        if (links.stream().noneMatch(l -> l.name().equals(tip))) {
            throw new InvalidModelException("Tip link " + tip + " is not in the URDF");
        }
        var parentJoint = UrdfParser.byChild(this);
        var path = new ArrayList<Joint>();
        for (var link = tip; !link.equals(base); ) {
            var joint = parentJoint.get(link);
            if (joint == null) {
                throw new InvalidModelException(tip + " is not below " + base + " in the kinematic tree");
            }
            path.add(joint);
            link = joint.parent();
        }
        Collections.reverse(path);
        var movable = path.stream().filter(Joint::movable).toList();
        if (movable.isEmpty()) {
            throw new InvalidModelException("No movable joint between " + base + " and " + tip);
        }
        return movable;
    }

    /**
     * Best guess for the arm's tip: follow the only branch that still contains
     * moving joints (mimic fingers count); stop where the tree splits (gripper);
     * then follow a single chain of fixed joints to its end (flange -> tool0).
     */
    public String guessTip(String base) {
        Map<String, List<Joint>> children = new HashMap<>();
        joints.forEach(j -> children.computeIfAbsent(j.parent(), k -> new ArrayList<>()).add(j));
        var link = base;
        while (true) {
            var kids = children.getOrDefault(link, List.of());
            var moving = kids.stream().filter(j -> moves(j) || hasMovableBelow(j.child(), children)).toList();
            if (moving.size() == 1) {
                link = moving.get(0).child();
            } else if (moving.isEmpty() && kids.size() == 1) {
                link = kids.get(0).child();
            } else {
                return link;
            }
        }
    }

    /** Any non-fixed joint, mimic ones included: they still split the tree. */
    private static boolean moves(Joint j) {
        return !j.type().equals("fixed");
    }

    private static boolean hasMovableBelow(String link, Map<String, List<Joint>> children) {
        for (var j : children.getOrDefault(link, List.of())) {
            if (moves(j) || hasMovableBelow(j.child(), children)) {
                return true;
            }
        }
        return false;
    }
}
