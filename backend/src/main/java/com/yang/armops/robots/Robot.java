package com.yang.armops.robots;

import com.yang.armops.gateway.RobotEndpoint;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "robots")
@Getter
@Setter
@NoArgsConstructor
public class Robot {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;

    /**
     * The simulation runtime this robot runs on, e.g. http://sim-runtime-1:8090.
     * Null while it is not simulating (runtimes are a shared pool).
     */
    private String baseUrl;

    private boolean enabled = true;

    /** The robot model this robot simulates (one robot per model). */
    private Long modelId;

    /** Scene loaded with the model; null = floor only. */
    private Long sceneId;

    /** Last start / run / manual move: the least recently used idle runtime is taken over first. */
    private Instant lastUsedAt;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    public RobotEndpoint toEndpoint() {
        return new RobotEndpoint(id, name, baseUrl);
    }
}
