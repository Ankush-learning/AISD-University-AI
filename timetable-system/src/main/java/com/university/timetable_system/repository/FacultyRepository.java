package com.university.timetable_system.repository;

import com.university.timetable_system.entity.Faculty;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface FacultyRepository extends JpaRepository<Faculty, Long> {
    List<Faculty> findByDepartment_Id(Long departmentId);
    Optional<Faculty> findByUser_Id(Long userId);
}
