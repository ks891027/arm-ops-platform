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

    /** e.g. http://192.168.1.112:8591 (web_console) or http://mock-robot-1:8090 */
    private String baseUrl;

    private boolean enabled = true;

    /** Set for simulated robots: the model the simulation runtime at baseUrl runs. */
    private Long modelId;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    public RobotEndpoint toEndpoint() {
        return new RobotEndpoint(id, name, baseUrl);
    }
}
