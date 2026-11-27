package com.yang.armops.poses;

import org.springframework.data.jpa.repository.JpaRepository;

public interface PoseRepository extends JpaRepository<Pose, Long> {
    boolean existsByName(String name);
}
