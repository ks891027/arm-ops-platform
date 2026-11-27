package com.yang.armops.poses;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.List;

@Entity
@Table(name = "poses")
@Getter
@Setter
@NoArgsConstructor
public class Pose {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;

    /** 6 joint angles in radians, shoulder_pan .. wrist_3. */
    @Convert(converter = JointsConverter.class)
    private List<Double> joints;

    private Long createdBy;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;
}
