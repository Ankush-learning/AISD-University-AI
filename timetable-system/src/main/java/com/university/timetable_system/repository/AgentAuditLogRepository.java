package com.university.timetable_system.repository;

import com.university.timetable_system.entity.AgentAuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface AgentAuditLogRepository extends JpaRepository<AgentAuditLog, Long> {
    Optional<AgentAuditLog> findByRunId(String runId);
    List<AgentAuditLog> findTop30ByOrderByCreatedAtDesc();
}
