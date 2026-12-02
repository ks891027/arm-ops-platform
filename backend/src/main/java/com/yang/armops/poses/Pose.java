package com.yang.armops.poses;

import com.yang.armops.gateway.TcpPose;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Generated;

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

    /** Joint angles in radians, base to tool. Arms with another number of joints cannot use it. */
    @Convert(converter = JointsConverter.class)
    private List<Double> joints;

    /** Where the tool was, world frame (null when typed in by hand): any arm can go there. */
    @Convert(converter = TcpConverter.class)
    private TcpPose tcp;

    /** The robot model it was saved on, if any. */
    private Long modelId;

    private Long createdBy;

    @Generated
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;
}
