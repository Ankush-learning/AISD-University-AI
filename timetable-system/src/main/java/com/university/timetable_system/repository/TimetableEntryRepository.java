package com.university.timetable_system.repository;

import com.university.timetable_system.entity.TimetableEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TimetableEntryRepository extends JpaRepository<TimetableEntry, Long> {
    List<TimetableEntry> findByTimetable_Id(Long timetableId);
    void deleteByTimetable_Id(Long timetableId);
}
