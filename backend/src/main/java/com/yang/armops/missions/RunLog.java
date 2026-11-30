package com.yang.armops.missions;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** A line printed by a running program (log block, errors). */
@Entity
@Table(name = "run_logs")
@Getter
@Setter
@NoArgsConstructor
public class RunLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long runId;

    private String blockId;

    private String level;

    private String message;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;
}
