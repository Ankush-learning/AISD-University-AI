package com.university.timetable_system.repository;

import com.university.timetable_system.entity.Course;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface CourseRepository extends JpaRepository<Course, Long> {
    List<Course> findByDepartment_Id(Long departmentId);
}
