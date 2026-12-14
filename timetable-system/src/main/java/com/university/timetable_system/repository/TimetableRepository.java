package com.university.timetable_system.repository;

import com.university.timetable_system.entity.Timetable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TimetableRepository extends JpaRepository<Timetable, Long> {
    List<Timetable> findAllByOrderByCreatedAtDesc();
    List<Timetable> findByDepartment_IdOrderByCreatedAtDesc(Long departmentId);
    List<Timetable> findByStatusOrderByPublishedAtDesc(String status);
}
