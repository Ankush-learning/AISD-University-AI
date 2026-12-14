package com.university.timetable_system.repository;

import com.university.timetable_system.entity.CourseOffering;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface CourseOfferingRepository extends JpaRepository<CourseOffering, Long> {
    List<CourseOffering> findBySection_Program_Department_IdAndSection_Semester_Id(Long departmentId, Long semesterId);
    List<CourseOffering> findByFaculty_Id(Long facultyId);
    List<CourseOffering> findBySection_Id(Long sectionId);
}
