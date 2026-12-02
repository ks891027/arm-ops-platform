package com.yang.armops.models;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Generated;

import java.time.Instant;

/** An uploaded robot description. The files live in object storage under storageKey. */
@Entity
@Table(name = "robot_models")
@Getter
@Setter
@NoArgsConstructor
public class RobotModel {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;

    private String robotName;

    private String storageKey;

    private String urdfPath;

    /** URDF with every mesh filename rewritten to a path inside the package. */
    @Lob
    private String urdf;

    /** UrdfStructure as JSON. */
    @Lob
    private String structure;

    /** SimParams as JSON. */
    @Lob
    private String params;

    /** List of strings as JSON. */
    @Lob
    private String warnings;

    private int fileCount;

    private long sizeBytes;

    private Long createdBy;

    @Generated
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    private Instant updatedAt;
}
