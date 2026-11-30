package com.yang.armops.missions;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RunLogRepository extends JpaRepository<RunLog, Long> {
    List<RunLog> findTop500ByRunIdOrderByIdAsc(Long runId);
}
