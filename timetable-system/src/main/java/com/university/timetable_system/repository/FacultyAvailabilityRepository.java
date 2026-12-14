package com.university.timetable_system.repository;

import com.university.timetable_system.entity.FacultyAvailability;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface FacultyAvailabilityRepository extends JpaRepository<FacultyAvailability, Long> {
    List<FacultyAvailability> findByFaculty_Id(Long facultyId);
    Optional<FacultyAvailability> findByFaculty_IdAndTimeSlot_Id(Long facultyId, Long timeSlotId);
    void deleteByFaculty_Id(Long facultyId);
}
