package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "faculty_availability")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class FacultyAvailability {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "faculty_id", nullable = false)
    private Faculty faculty;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "time_slot_id", nullable = false)
    private TimeSlot timeSlot;

    @Column(name = "is_available", nullable = false)
    @Builder.Default
    private Boolean isAvailable = true;

    @Column(length = 200)
    private String reason;
}
