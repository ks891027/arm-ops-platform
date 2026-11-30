package com.yang.armops.missions;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A reusable task. Either a list of poses to visit (steps, the original
 * format) or a block program built in the Blockly editor (program).
 */
@Entity
@Table(name = "missions")
@Getter
@Setter
@NoArgsConstructor
public class Mission {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;

    private String description;

    private Long createdBy;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    /** Compiled program JSON (see programs.Program); null for step missions. */
    @Lob
    private String program;

    /** Blockly workspace JSON, stored as-is so the editor can reopen the program. */
    @Lob
    private String workspace;

    private Instant updatedAt;

    @OneToMany(mappedBy = "mission", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("stepOrder ASC")
    private List<MissionStep> steps = new ArrayList<>();

    public void addStep(MissionStep step) {
        step.setMission(this);
        step.setStepOrder(steps.size() + 1);
        steps.add(step);
    }
}
