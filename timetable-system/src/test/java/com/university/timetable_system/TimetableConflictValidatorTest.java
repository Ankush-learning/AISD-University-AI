package com.university.timetable_system;

import com.university.timetable_system.dto.SchedulerDtos.ConflictDetail;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.validation.TimetableConflictValidator;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TimetableConflictValidatorTest {

    private final TimetableConflictValidator validator = new TimetableConflictValidator();

    @Test
    void detectsFacultyOverlapAndCapacityViolation() {
        User u = User.builder().id(1L).fullName("Prof. A").email("a@u.edu").build();
        Faculty fac = Faculty.builder().id(1L).user(u).employeeCode("F1").designation("Prof").build();
        Section sec1 = Section.builder().id(1L).name("CSE-1A").studentStrength(60).build();
        Section sec2 = Section.builder().id(2L).name("CSE-3A").studentStrength(50).build();
        Room smallRoom = Room.builder().id(1L).roomNumber("R-101").capacity(40).roomType("CLASSROOM").build();
        Room bigRoom = Room.builder().id(2L).roomNumber("R-102").capacity(70).roomType("CLASSROOM").build();
        TimeSlot slot = TimeSlot.builder().id(1L).dayOfWeek(1).slotIndex(1)
                .startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(10, 0)).durationMinutes(60).isBreak(false).build();
        Course c = Course.builder().id(1L).code("CS101").title("Intro").build();

        CourseOffering o1 = CourseOffering.builder().id(1L).course(c).section(sec1).faculty(fac)
                .sessionsPerWeek(1).durationSlots(1).sessionType("LECTURE").requiredRoomType("CLASSROOM").build();
        CourseOffering o2 = CourseOffering.builder().id(2L).course(c).section(sec2).faculty(fac)
                .sessionsPerWeek(1).durationSlots(1).sessionType("LECTURE").requiredRoomType("CLASSROOM").build();

        TimetableEntry e1 = TimetableEntry.builder().id(1L).courseOffering(o1).room(smallRoom).startTimeSlot(slot).durationSlots(1).build();
        TimetableEntry e2 = TimetableEntry.builder().id(2L).courseOffering(o2).room(bigRoom).startTimeSlot(slot).durationSlots(1).build();

        EntrySlot es1 = EntrySlot.builder().id(1L).timetableEntry(e1).timeSlot(slot).room(smallRoom).faculty(fac).section(sec1).slotOrder(1).build();
        EntrySlot es2 = EntrySlot.builder().id(2L).timetableEntry(e2).timeSlot(slot).room(bigRoom).faculty(fac).section(sec2).slotOrder(1).build();

        List<ConflictDetail> conflicts = validator.validate(List.of(e1, e2), List.of(es1, es2));
        assertTrue(conflicts.stream().anyMatch(x -> "FACULTY_OVERLAP".equals(x.getConflictType())));
        assertTrue(conflicts.stream().anyMatch(x -> "ROOM_CAPACITY".equals(x.getConflictType())));
    }
}
