package com.yang.armops.comparisons;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Generated;

import java.time.Instant;

/** "Can these arms do this task in this scene?": one run per arm, one after the other. */
@Entity
@Table(name = "comparisons")
@Getter
@Setter
@NoArgsConstructor
public class Comparison {
    public enum Status { QUEUED, RUNNING, DONE, CANCELED, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long missionId;

    private Long sceneId;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    private Status status;

    /** JSON list of {@link ComparisonEntry}, in the order the arms run. */
    @Lob
    private String results;

    private Long createdBy;

    @Generated
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    private Instant finishedAt;
}
