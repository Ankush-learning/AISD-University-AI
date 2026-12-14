package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "reallocation_requests")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ReallocationRequestEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "timetable_id", nullable = false)
    private Timetable timetable;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "timetable_entry_id")
    private TimetableEntry timetableEntry;

    @Column(name = "disruption_type", nullable = false, length = 30)
    private String disruptionType;

    @Column(columnDefinition = "TEXT")
    private String reason;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "original_faculty_id")
    private Faculty originalFaculty;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "substitute_faculty_id")
    private Faculty substituteFaculty;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "original_room_id")
    private Room originalRoom;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "alternate_room_id")
    private Room alternateRoom;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "original_start_slot_id")
    private TimeSlot originalStartSlot;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "new_start_slot_id")
    private TimeSlot newStartSlot;

    @Column(name = "strategy_applied", nullable = false, length = 40)
    private String strategyApplied;

    @Column(name = "response_time_ms", nullable = false)
    @Builder.Default
    private Double responseTimeMs = 0.0;

    @Column(nullable = false, length = 20)
    @Builder.Default
    private String status = "APPLIED";

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "requested_by")
    private User requestedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}
