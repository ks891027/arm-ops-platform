package com.yang.armops.missions;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MissionRepository extends JpaRepository<Mission, Long> {
    @EntityGraph(attributePaths = {"steps", "steps.pose"})
    @Query("SELECT m FROM Mission m WHERE m.id = :id")
    Optional<Mission> findWithSteps(@Param("id") Long id);

    @EntityGraph(attributePaths = {"steps", "steps.pose"})
    @Query("SELECT m FROM Mission m ORDER BY m.name")
    List<Mission> findAllWithSteps();

    boolean existsByName(String name);

    Optional<Mission> findByName(String name);
}
