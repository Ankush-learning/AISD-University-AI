package com.university.timetable_system.repository;

import com.university.timetable_system.entity.FacultyPreference;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface FacultyPreferenceRepository extends JpaRepository<FacultyPreference, Long> {
    List<FacultyPreference> findByFaculty_Id(Long facultyId);
    void deleteByFaculty_Id(Long facultyId);
}
