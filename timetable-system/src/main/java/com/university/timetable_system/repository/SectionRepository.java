package com.university.timetable_system.repository;

import com.university.timetable_system.entity.Section;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface SectionRepository extends JpaRepository<Section, Long> {
    List<Section> findByProgram_Department_IdAndSemester_Id(Long departmentId, Long semesterId);
}
