package com.yang.armops.robots;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RobotRepository extends JpaRepository<Robot, Long> {
    List<Robot> findByEnabledTrue();

    boolean existsByName(String name);

    boolean existsByModelId(Long modelId);

    List<Robot> findByEnabledTrueAndModelIdIsNotNull();

    Optional<Robot> findByModelId(Long modelId);
}
