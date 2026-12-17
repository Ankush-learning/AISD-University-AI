package com.university.timetable_system.repository;

import com.university.timetable_system.entity.EntrySlot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface EntrySlotRepository extends JpaRepository<EntrySlot, Long> {
    List<EntrySlot> findByTimetable_Id(Long timetableId);
    List<EntrySlot> findByTimetableEntry_Id(Long timetableEntryId);
    List<EntrySlot> findByTimetable_IdAndFaculty_Id(Long timetableId, Long facultyId);
    List<EntrySlot> findByTimetable_IdAndSection_Id(Long timetableId, Long sectionId);
    List<EntrySlot> findByTimetable_IdAndRoom_Id(Long timetableId, Long roomId);
    void deleteByTimetable_Id(Long timetableId);
    void deleteByTimetableEntry_Id(Long timetableEntryId);

    @Query("""
            SELECT es FROM EntrySlot es
            JOIN FETCH es.timetable t
            JOIN FETCH es.timeSlot
            JOIN FETCH es.room
            JOIN FETCH es.faculty f
            JOIN FETCH f.user
            WHERE t.semester.id = :semesterId
              AND t.status = 'PUBLISHED'
              AND (:excludeTimetableId IS NULL OR t.id <> :excludeTimetableId)
            """)
    List<EntrySlot> findPublishedSlotsInSemesterExcluding(
            @Param("semesterId") Long semesterId,
            @Param("excludeTimetableId") Long excludeTimetableId);
}
