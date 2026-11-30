package com.yang.armops.robots;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RobotRepository extends JpaRepository<Robot, Long> {
    List<Robot> findByEnabledTrue();

    boolean existsByName(String name);

    boolean existsByModelId(Long modelId);

    List<Robot> findByEnabledTrueAndModelIdIsNotNull();
}
