package com.university.timetable_system.repository;

import com.university.timetable_system.entity.SchedulingConstraint;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface SchedulingConstraintRepository extends JpaRepository<SchedulingConstraint, Long> {
    List<SchedulingConstraint> findByDepartment_IdOrDepartmentIsNull(Long departmentId);
}
