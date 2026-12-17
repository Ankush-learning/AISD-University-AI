package com.university.timetable_system;

import com.university.timetable_system.dto.SchedulerDtos.ConflictDetail;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.validation.TimetableConflictValidator;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    @Test
    void detectsElectiveSyncDurationNonConsecutiveUnavailUnqualifiedAndSessionCount() {
        TimeSlot m1 = TimeSlot.builder().id(1L).dayOfWeek(1).slotIndex(1).isBreak(false).label("Mon P1").build();
        TimeSlot m2 = TimeSlot.builder().id(2L).dayOfWeek(1).slotIndex(2).isBreak(false).label("Mon P2").build();
        TimeSlot m4 = TimeSlot.builder().id(5L).dayOfWeek(1).slotIndex(5).isBreak(false).label("Mon P4").build();

        Department dept = Department.builder().id(1L).code("CSE").name("CSE").build();
        Course c1 = Course.builder().id(10L).department(dept).code("CS310").title("ML").build();
        Course c2 = Course.builder().id(11L).department(dept).code("CS311").title("Sec").build();
        Course labCourse = Course.builder().id(12L).department(dept).code("CS201L").title("DSA Lab").build();

        User u1 = User.builder().id(1L).fullName("Prof. A").email("a@u.edu").build();
        User u2 = User.builder().id(2L).fullName("Prof. B").email("b@u.edu").build();
        User uSub = User.builder().id(3L).fullName("Prof. Unqualified").email("u@u.edu").build();

        Faculty f1 = Faculty.builder().id(1L).user(u1).department(dept).qualifiedCourses(Set.of(c1, labCourse)).build();
        Faculty f2 = Faculty.builder().id(2L).user(u2).department(dept).qualifiedCourses(Set.of(c2)).build();
        Faculty fUnqual = Faculty.builder().id(3L).user(uSub).department(dept).qualifiedCourses(Set.of(c2)).build();

        Section sec = Section.builder().id(1L).name("CSE-3A").studentStrength(60).build();
        Room r1 = Room.builder().id(1L).roomNumber("LH-101").capacity(40).roomType("CLASSROOM").isAvailable(true).build();
        Room r2 = Room.builder().id(2L).roomNumber("LH-102").capacity(40).roomType("CLASSROOM").isAvailable(true).build();
        Room labRoom = Room.builder().id(3L).roomNumber("CS-LAB1").capacity(65).roomType("LAB").isAvailable(true).build();

        CourseOffering o1 = CourseOffering.builder()
                .id(1L).course(c1).section(sec).faculty(f1).sessionsPerWeek(1).durationSlots(1)
                .sessionType("LECTURE").requiredRoomType("CLASSROOM").build();
        CourseOffering o2 = CourseOffering.builder()
                .id(2L).course(c2).section(sec).faculty(f2).sessionsPerWeek(1).durationSlots(1)
                .sessionType("LECTURE").requiredRoomType("CLASSROOM").build();
        CourseOffering oLab = CourseOffering.builder()
                .id(3L).course(labCourse).section(sec).faculty(f1).sessionsPerWeek(2).durationSlots(2)
                .sessionType("LAB").requiredRoomType("LAB").build();

        ElectiveGroup eg = ElectiveGroup.builder()
                .id(1L).code("EL-1").name("Basket 1").mustBeParallel(true).offerings(Set.of(o1, o2)).build();

        // o1 at m1, o2 moved to m2 (ELECTIVE_SYNC_VIOLATION!), f1 unavailable at m1, fUnqual teaching lab
        TimetableEntry e1 = TimetableEntry.builder().id(1L).courseOffering(o1).room(r1).startTimeSlot(m1).durationSlots(1).build();
        TimetableEntry e2 = TimetableEntry.builder().id(2L).courseOffering(o2).room(r2).startTimeSlot(m2).durationSlots(1).build();
        TimetableEntry eLab = TimetableEntry.builder().id(3L).courseOffering(oLab).room(labRoom).startTimeSlot(m1).durationSlots(2).build();

        EntrySlot es1 = EntrySlot.builder().timetableEntry(e1).timeSlot(m1).room(r1).faculty(f1).section(sec).electiveGroup(eg).slotOrder(1).build();
        EntrySlot es2 = EntrySlot.builder().timetableEntry(e2).timeSlot(m2).room(r2).faculty(f2).section(sec).electiveGroup(eg).slotOrder(1).build();
        // Lab uses m1 and m4 (non-consecutive) and fUnqual != f1 (unqualified substitute)
        EntrySlot esLab1 = EntrySlot.builder().timetableEntry(eLab).timeSlot(m1).room(labRoom).faculty(fUnqual).section(sec).slotOrder(1).build();
        EntrySlot esLab2 = EntrySlot.builder().timetableEntry(eLab).timeSlot(m4).room(labRoom).faculty(fUnqual).section(sec).slotOrder(2).build();

        TimetableConflictValidator.ValidationContext ctx = new TimetableConflictValidator.ValidationContext(
                List.of(),
                Map.of(1L, Set.of(1L)),
                List.of(o1, o2, oLab),
                List.of(eg),
                true,
                true
        );

        List<ConflictDetail> allConflicts = validator.validate(
                List.of(e1, e2, eLab),
                List.of(es1, es2, esLab1, esLab2),
                ctx
        );
        Set<String> types = new HashSet<>();
        allConflicts.forEach(c -> types.add(c.getConflictType()));

        assertTrue(types.contains("ELECTIVE_SYNC_VIOLATION"), "Should flag desynchronized parallel electives");
        assertTrue(types.contains("FACULTY_UNAVAILABLE"), "Should flag faculty unavailability");
        assertTrue(types.contains("FACULTY_UNQUALIFIED"), "Should flag unqualified substitute faculty");
        assertTrue(types.contains("NON_CONSECUTIVE_SLOTS"), "Should flag non-consecutive lab slots");
        assertTrue(types.contains("SESSION_COUNT_MISMATCH"), "Should flag oLab scheduled 1x instead of 2x");
    }

    @Test
    void detectsDurationMismatchWhenOccupiedSlotsDoNotMatchOfferingDuration() {
        TimeSlot m1 = TimeSlot.builder().id(1L).dayOfWeek(1).slotIndex(1).isBreak(false).label("Mon P1").build();
        Department dept = Department.builder().id(1L).code("CSE").name("CSE").build();
        Course labCourse = Course.builder().id(12L).department(dept).code("CS201L").title("DSA Lab").build();
        User u1 = User.builder().id(1L).fullName("Prof. A").email("a@u.edu").build();
        Faculty f1 = Faculty.builder().id(1L).user(u1).department(dept).qualifiedCourses(Set.of(labCourse)).build();
        Section sec = Section.builder().id(1L).name("CSE-3A").studentStrength(50).build();
        Room labRoom = Room.builder().id(3L).roomNumber("CS-LAB1").capacity(65).roomType("LAB").isAvailable(true).build();

        CourseOffering oLab = CourseOffering.builder()
                .id(3L).course(labCourse).section(sec).faculty(f1).sessionsPerWeek(1).durationSlots(2)
                .sessionType("LAB").requiredRoomType("LAB").build();
        TimetableEntry eLab = TimetableEntry.builder().id(3L).courseOffering(oLab).room(labRoom).startTimeSlot(m1).durationSlots(2).build();
        EntrySlot onlyOneSlot = EntrySlot.builder().timetableEntry(eLab).timeSlot(m1).room(labRoom).faculty(f1).section(sec).slotOrder(1).build();

        List<ConflictDetail> conflicts = validator.validate(List.of(eLab), List.of(onlyOneSlot));
        assertTrue(conflicts.stream().anyMatch(c -> "DURATION_MISMATCH".equals(c.getConflictType())));
    }
}
