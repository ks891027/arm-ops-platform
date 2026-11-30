package com.yang.armops.comparisons;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface ComparisonRepository extends JpaRepository<Comparison, Long> {
    List<Comparison> findTop20ByOrderByIdDesc();

    List<Comparison> findTop20ByMissionIdOrderByIdDesc(Long missionId);

    List<Comparison> findByStatusIn(Collection<Comparison.Status> statuses);
}
