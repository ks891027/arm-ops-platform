package com.yang.armops.robots;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** One status transition seen by the telemetry poller (e.g. executing:check -> failed:ethercat_protection). */
@Entity
@Table(name = "robot_events")
@Getter
@Setter
@NoArgsConstructor
public class RobotEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long robotId;

    private String status;

    private String previousStatus;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;
}
