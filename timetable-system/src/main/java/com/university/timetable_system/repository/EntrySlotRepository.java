package com.university.timetable_system.repository;

import com.university.timetable_system.entity.EntrySlot;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface EntrySlotRepository extends JpaRepository<EntrySlot, Long> {
    List<EntrySlot> findByTimetable_Id(Long timetableId);
    List<EntrySlot> findByTimetableEntry_Id(Long timetableEntryId);
    List<EntrySlot> findByTimetable_IdAndFaculty_Id(Long timetableId, Long facultyId);
    List<EntrySlot> findByTimetable_IdAndSection_Id(Long timetableId, Long sectionId);
    List<EntrySlot> findByTimetable_IdAndRoom_Id(Long timetableId, Long roomId);
    void deleteByTimetable_Id(Long timetableId);
    void deleteByTimetableEntry_Id(Long timetableEntryId);
}
