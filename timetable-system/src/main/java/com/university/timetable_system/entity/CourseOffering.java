package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;
import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "course_offerings")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class CourseOffering {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "course_id", nullable = false)
    private Course course;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "section_id", nullable = false)
    private Section section;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "faculty_id", nullable = false)
    private Faculty faculty;

    @Column(name = "sessions_per_week", nullable = false)
    private Integer sessionsPerWeek;

    @Column(name = "duration_slots", nullable = false)
    @Builder.Default
    private Integer durationSlots = 1;

    @Column(name = "session_type", nullable = false, length = 20)
    private String sessionType;

    @Column(name = "required_room_type", nullable = false, length = 30)
    private String requiredRoomType;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "preferred_slot_id")
    private TimeSlot preferredSlot;

    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(
        name = "course_offering_required_features",
        joinColumns = @JoinColumn(name = "course_offering_id"),
        inverseJoinColumns = @JoinColumn(name = "feature_id")
    )
    @Builder.Default
    private Set<RoomFeature> requiredFeatures = new HashSet<>();
}
