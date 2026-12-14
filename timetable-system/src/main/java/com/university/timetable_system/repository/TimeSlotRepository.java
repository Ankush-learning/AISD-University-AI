package com.university.timetable_system.repository;

import com.university.timetable_system.entity.TimeSlot;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TimeSlotRepository extends JpaRepository<TimeSlot, Long> {
    List<TimeSlot> findAllByOrderByDayOfWeekAscSlotIndexAsc();
}
