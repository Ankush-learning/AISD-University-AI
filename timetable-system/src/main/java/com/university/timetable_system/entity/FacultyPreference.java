package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "faculty_preferences")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class FacultyPreference {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "faculty_id", nullable = false)
    private Faculty faculty;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "time_slot_id", nullable = false)
    private TimeSlot timeSlot;

    @Column(name = "preference_level", nullable = false, length = 20)
    @Builder.Default
    private String preferenceLevel = "NEUTRAL";

    @Column(nullable = false)
    @Builder.Default
    private Integer weight = 5;
}
