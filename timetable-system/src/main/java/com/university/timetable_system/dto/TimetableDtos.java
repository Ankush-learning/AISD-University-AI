package com.university.timetable_system.dto;

import jakarta.validation.constraints.NotNull;
import lombok.*;
import java.util.List;
import java.util.Map;

public class TimetableDtos {

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class GenerateRequest {
        @NotNull private Long departmentId;
        @NotNull private Long semesterId;
        private String name;
        private Integer timeLimitSeconds = 30;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ReviewRequest {
        @NotNull private String action; // APPROVE or REJECT
        private String comments;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ConflictReportRequest {
        private Long timetableId;
        private String message;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ReallocateTriggerRequest {
        @NotNull private String disruptionType; // FACULTY_LEAVE, ROOM_UNAVAILABLE, SPECIAL_EVENT
        private Long affectedFacultyId;
        private Long affectedRoomId;
        private Integer affectedDayOfWeek;
        private List<Long> affectedSlotIds;
        private String reason;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class ReallocateApplyRequest {
        @NotNull private Long entryId;
        @NotNull private String disruptionType;
        @NotNull private String strategy;
        private String reason;
        private Long substituteFacultyId;
        private Long alternateRoomId;
        private Long newStartSlotId;
        private List<Long> newOccupiedSlotIds;
        private Double responseTimeMs;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class EntryView {
        private Long entryId;
        private Long courseOfferingId;
        private String courseCode;
        private String courseTitle;
        private String sessionType;
        private Long facultyId;
        private String facultyName;
        private Long sectionId;
        private String sectionName;
        private Long roomId;
        private String roomNumber;
        private String building;
        private Long startTimeSlotId;
        private Integer dayOfWeek;
        private Integer slotIndex;
        private String startTime;
        private String endTime;
        private Integer durationSlots;
        private List<Long> occupiedSlotIds;
        private Long electiveGroupId;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class TimetableDetailResponse {
        private Long id;
        private String name;
        private Long departmentId;
        private String departmentName;
        private Long semesterId;
        private String semesterName;
        private String status;
        private String solverStatus;
        private Double objectiveScore;
        private Integer conflictCount;
        private Double roomUtilizationPct;
        private Double activeRoomUtilizationPct;
        private Double facultyUtilizationPct;
        private Double facultyPreferenceSatisfactionPct;
        private String reviewComments;
        private List<EntryView> entries;
        private List<String> warnings;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class StatisticsResponse {
        private Long timetableId;
        private Double roomUtilizationPct;
        private Double activeRoomUtilizationPct;
        private Double facultyUtilizationPct;
        private Double facultyPreferenceSatisfactionPct;
        private Integer totalEntries;
        private Integer conflictCount;
        private Double objectiveScore;
        private List<Map<String, Object>> roomBreakdown;
        private List<Map<String, Object>> facultyWorkload;
    }
}
