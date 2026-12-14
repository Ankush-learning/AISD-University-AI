package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "timetables")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Timetable {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "department_id", nullable = false)
    private Department department;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "semester_id", nullable = false)
    private Semester semester;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(nullable = false, length = 30)
    @Builder.Default
    private String status = "DRAFT";

    @Column(name = "solver_status", length = 40)
    private String solverStatus;

    @Column(name = "objective_score")
    private Double objectiveScore;

    @Column(name = "conflict_count", nullable = false)
    @Builder.Default
    private Integer conflictCount = 0;

    @Column(name = "room_utilization_pct")
    private Double roomUtilizationPct;

    @Column(name = "active_room_utilization_pct")
    private Double activeRoomUtilizationPct;

    @Column(name = "faculty_utilization_pct")
    private Double facultyUtilizationPct;

    @Column(name = "faculty_preference_satisfaction_pct")
    private Double facultyPreferenceSatisfactionPct;

    @Column(name = "review_comments", columnDefinition = "TEXT")
    private String reviewComments;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "created_by")
    private User createdBy;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "approved_by")
    private User approvedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "published_at")
    private LocalDateTime publishedAt;
}
