package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "timetable_versions")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class TimetableVersion {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "timetable_id", nullable = false)
    private Timetable timetable;

    @Column(name = "version_number", nullable = false)
    private Integer versionNumber;

    @Column(name = "status_at_snapshot", nullable = false, length = 30)
    private String statusAtSnapshot;

    @Column(name = "objective_score")
    private Double objectiveScore;

    @Column(name = "change_summary", columnDefinition = "TEXT")
    private String changeSummary;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "created_by")
    private User createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}
