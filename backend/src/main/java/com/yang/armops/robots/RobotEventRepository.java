package com.yang.armops.robots;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RobotEventRepository extends JpaRepository<RobotEvent, Long> {
    Page<RobotEvent> findByRobotIdOrderByIdDesc(Long robotId, Pageable pageable);
}
