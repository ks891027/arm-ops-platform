package com.yang.armops.missions;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface MissionRunRepository extends JpaRepository<MissionRun, Long> {
    @EntityGraph(attributePaths = {"mission", "robot"})
    Page<MissionRun> findAllByOrderByIdDesc(Pageable pageable);

    @EntityGraph(attributePaths = {"mission", "robot"})
    Page<MissionRun> findByRobotIdOrderByIdDesc(Long robotId, Pageable pageable);

    boolean existsByRobotIdAndStatusIn(Long robotId, Collection<MissionStatus> statuses);

    List<MissionRun> findByStatusIn(Collection<MissionStatus> statuses);

    boolean existsByMissionId(Long missionId);
}
