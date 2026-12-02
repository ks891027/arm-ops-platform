package com.yang.armops.missions;

import com.yang.armops.robots.Robot;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Generated;

import java.time.Instant;

/** One execution of a mission on one robot. */
@Entity
@Table(name = "mission_runs")
@Getter
@NoArgsConstructor
public class MissionRun {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_id")
    private Mission mission;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "robot_id")
    private Robot robot;

    @Enumerated(EnumType.STRING)
    private MissionStatus status;

    @Setter
    private Integer currentStep;

    /** Block the program is executing (or failed on), for highlighting in the editor. */
    @Setter
    private String currentBlock;

    private int totalSteps;

    private String message;

    private Long requestedBy;

    /** Scene the arm was simulated in (null = floor only). */
    @Setter
    private Long sceneId;

    /** Set when the run is part of a multi-arm comparison. */
    @Setter
    private Long comparisonId;

    @Generated
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    private Instant startedAt;

    private Instant finishedAt;

    /** robot id while active, NULL afterwards; unique in the DB (see V1 migration). */
    @Getter(AccessLevel.NONE)
    private Long activeRobotId;

    @Version
    private Long version;

    public MissionRun(Mission mission, Robot robot, Long requestedBy) {
        this.mission = mission;
        this.robot = robot;
        this.requestedBy = requestedBy;
        this.totalSteps = mission.getSteps().size();
        this.status = MissionStatus.QUEUED;
        this.activeRobotId = robot.getId();
    }

    /** mission_runs.message is VARCHAR(500); robot error texts can be longer. */
    public void setMessage(String message) {
        this.message = message == null || message.length() <= 500 ? message : message.substring(0, 497) + "...";
    }

    public void transitionTo(MissionStatus next, String message) {
        if (!status.canTransitionTo(next)) {
            throw new InvalidRunStateException(id, status, next);
        }
        status = next;
        if (message != null) {
            setMessage(message);
        }
        if (next == MissionStatus.RUNNING) {
            startedAt = Instant.now();
        }
        if (!next.isActive()) {
            finishedAt = Instant.now();
            activeRobotId = null; // frees the robot for the next run
        }
    }
}
