package com.university.timetable_system.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.*;
import java.util.List;
import java.util.Map;

public class SchedulerDtos {

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class TimeSlotPayload {
        private Long id;
        @JsonProperty("day_of_week") private Integer dayOfWeek;
        @JsonProperty("slot_index") private Integer slotIndex;
        @JsonProperty("start_time") private String startTime;
        @JsonProperty("end_time") private String endTime;
        @JsonProperty("duration_minutes") private Integer durationMinutes;
        @JsonProperty("is_break") private Boolean isBreak;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class RoomPayload {
        private Long id;
        @JsonProperty("room_number") private String roomNumber;
        private String building;
        private Integer capacity;
        @JsonProperty("room_type") private String roomType;
        @JsonProperty("is_available") private Boolean isAvailable;
        @JsonProperty("feature_ids") private List<Long> featureIds;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class SectionPayload {
        private Long id;
        private String name;
        @JsonProperty("student_strength") private Integer studentStrength;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class FacultyPayload {
        private Long id;
        private String name;
        @JsonProperty("department_id") private Long departmentId;
        @JsonProperty("max_weekly_hours") private Integer maxWeeklyHours;
        @JsonProperty("max_consecutive_hours") private Integer maxConsecutiveHours;
        @JsonProperty("unavailable_slot_ids") private List<Long> unavailableSlotIds;
        @JsonProperty("preferred_slot_ids") private List<Long> preferredSlotIds;
        @JsonProperty("avoid_slot_ids") private List<Long> avoidSlotIds;
        @JsonProperty("qualified_course_ids") private List<Long> qualifiedCourseIds;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class CourseOfferingPayload {
        private Long id;
        @JsonProperty("course_id") private Long courseId;
        @JsonProperty("course_code") private String courseCode;
        @JsonProperty("course_title") private String courseTitle;
        @JsonProperty("difficulty_level") private Integer difficultyLevel;
        @JsonProperty("section_id") private Long sectionId;
        @JsonProperty("faculty_id") private Long facultyId;
        @JsonProperty("sessions_per_week") private Integer sessionsPerWeek;
        @JsonProperty("duration_slots") private Integer durationSlots;
        @JsonProperty("session_type") private String sessionType;
        @JsonProperty("required_room_type") private String requiredRoomType;
        @JsonProperty("required_feature_ids") private List<Long> requiredFeatureIds;
        @JsonProperty("preferred_slot_id") private Long preferredSlotId;
        @JsonProperty("elective_group_id") private Long electiveGroupId;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class ElectiveGroupPayload {
        private Long id;
        private String code;
        private String name;
        @JsonProperty("section_id") private Long sectionId;
        @JsonProperty("offering_ids") private List<Long> offeringIds;
        @JsonProperty("must_be_parallel") private Boolean mustBeParallel;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class ConstraintPayload {
        @JsonProperty("constraint_code") private String constraintCode;
        @JsonProperty("constraint_type") private String constraintType;
        private Integer weight;
        @JsonProperty("is_enabled") private Boolean isEnabled;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class ExternalBookingPayload {
        @JsonProperty("timetable_id") private Long timetableId;
        @JsonProperty("timetable_name") private String timetableName;
        @JsonProperty("faculty_id") private Long facultyId;
        @JsonProperty("room_id") private Long roomId;
        @JsonProperty("time_slot_id") private Long timeSlotId;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class ScheduleEngineRequest {
        @JsonProperty("department_id") private Long departmentId;
        @JsonProperty("semester_id") private Long semesterId;
        @JsonProperty("time_limit_seconds") private Integer timeLimitSeconds;
        @JsonProperty("time_slots") private List<TimeSlotPayload> timeSlots;
        private List<RoomPayload> rooms;
        private List<SectionPayload> sections;
        private List<FacultyPayload> faculty;
        @JsonProperty("course_offerings") private List<CourseOfferingPayload> courseOfferings;
        @JsonProperty("elective_groups") private List<ElectiveGroupPayload> electiveGroups;
        private List<ConstraintPayload> constraints;
        @JsonProperty("external_bookings") private List<ExternalBookingPayload> externalBookings;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class ScheduledEntryResult {
        @JsonProperty("entry_id") private Long entryId;
        @JsonProperty("course_offering_id") private Long courseOfferingId;
        @JsonProperty("room_id") private Long roomId;
        @JsonProperty("start_time_slot_id") private Long startTimeSlotId;
        @JsonProperty("occupied_time_slot_ids") private List<Long> occupiedTimeSlotIds;
        @JsonProperty("duration_slots") private Integer durationSlots;
        @JsonProperty("faculty_id") private Long facultyId;
        @JsonProperty("section_id") private Long sectionId;
        @JsonProperty("elective_group_id") private Long electiveGroupId;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ConflictDetail {
        @JsonProperty("conflict_type") private String conflictType;
        private String message;
        @JsonProperty("time_slot_id") private Long timeSlotId;
        @JsonProperty("course_offering_id") private Long courseOfferingId;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class UnscheduledSession {
        @JsonProperty("course_offering_id") private Long courseOfferingId;
        @JsonProperty("course_code") private String courseCode;
        private String reason;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ScheduleEngineResponse {
        @JsonProperty("solver_status") private String solverStatus;
        @JsonProperty("objective_score") private Double objectiveScore;
        @JsonProperty("solve_time_seconds") private Double solveTimeSeconds;
        @JsonProperty("conflict_count") private Integer conflictCount;
        private List<ConflictDetail> conflicts;
        private List<ScheduledEntryResult> entries;
        @JsonProperty("room_utilization_pct") private Double roomUtilizationPct;
        @JsonProperty("active_room_utilization_pct") private Double activeRoomUtilizationPct;
        @JsonProperty("active_rooms_used") private Integer activeRoomsUsed;
        @JsonProperty("faculty_utilization_pct") private Double facultyUtilizationPct;
        @JsonProperty("faculty_preference_satisfaction_pct") private Double facultyPreferenceSatisfactionPct;
        private List<String> warnings;
        @JsonProperty("unscheduled_sessions") private List<UnscheduledSession> unscheduledSessions;
        private Map<String, Double> statistics;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class ReallocationEngineRequest {
        @JsonProperty("disruption_type") private String disruptionType;
        @JsonProperty("affected_faculty_id") private Long affectedFacultyId;
        @JsonProperty("affected_room_id") private Long affectedRoomId;
        @JsonProperty("affected_day_of_week") private Integer affectedDayOfWeek;
        @JsonProperty("affected_slot_ids") private List<Long> affectedSlotIds;
        private String reason;
        @JsonProperty("schedule_context") private ScheduleEngineRequest scheduleContext;
        @JsonProperty("current_entries") private List<ScheduledEntryResult> currentEntries;
    }
}
