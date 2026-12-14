package com.university.timetable_system.repository;

import com.university.timetable_system.entity.ElectiveGroup;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ElectiveGroupRepository extends JpaRepository<ElectiveGroup, Long> {
    List<ElectiveGroup> findByDepartment_IdAndSemester_Id(Long departmentId, Long semesterId);
}
