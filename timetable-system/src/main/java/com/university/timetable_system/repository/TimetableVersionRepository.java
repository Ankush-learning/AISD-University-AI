package com.university.timetable_system.repository;

import com.university.timetable_system.entity.TimetableVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TimetableVersionRepository extends JpaRepository<TimetableVersion, Long> {
    List<TimetableVersion> findByTimetable_IdOrderByVersionNumberDesc(Long timetableId);
    int countByTimetable_Id(Long timetableId);
}
