package com.university.timetable_system.repository;

import com.university.timetable_system.entity.ReallocationRequestEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ReallocationRequestRepository extends JpaRepository<ReallocationRequestEntity, Long> {
    List<ReallocationRequestEntity> findByTimetable_IdOrderByCreatedAtDesc(Long timetableId);
}
