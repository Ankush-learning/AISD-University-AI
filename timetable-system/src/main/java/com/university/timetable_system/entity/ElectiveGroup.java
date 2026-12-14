package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;
import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "elective_groups")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ElectiveGroup {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "department_id", nullable = false)
    private Department department;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "semester_id", nullable = false)
    private Semester semester;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "section_id", nullable = false)
    private Section section;

    @Column(nullable = false, unique = true, length = 30)
    private String code;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "must_be_parallel", nullable = false)
    @Builder.Default
    private Boolean mustBeParallel = true;

    @Column(columnDefinition = "TEXT")
    private String description;

    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(
        name = "elective_group_offerings",
        joinColumns = @JoinColumn(name = "elective_group_id"),
        inverseJoinColumns = @JoinColumn(name = "course_offering_id")
    )
    @Builder.Default
    private Set<CourseOffering> offerings = new HashSet<>();
}
