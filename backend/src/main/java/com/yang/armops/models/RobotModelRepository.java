package com.yang.armops.models;

import org.springframework.data.jpa.repository.JpaRepository;

public interface RobotModelRepository extends JpaRepository<RobotModel, Long> {
    boolean existsByName(String name);
}
