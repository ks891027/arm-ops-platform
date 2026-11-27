package com.yang.armops.missions;

import com.yang.armops.gateway.JointTarget;
import com.yang.armops.gateway.Speed;
import com.yang.armops.poses.Pose;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "mission_steps")
@Getter
@Setter
@NoArgsConstructor
public class MissionStep {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "mission_id")
    private Mission mission;

    private int stepOrder;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "pose_id")
    private Pose pose;

    @Enumerated(EnumType.STRING)
    private Speed speed;

    public JointTarget toTarget() {
        return new JointTarget(pose.getJoints(), speed);
    }
}
