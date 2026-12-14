package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;
import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "faculty")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Faculty {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "department_id", nullable = false)
    private Department department;

    @Column(name = "employee_code", nullable = false, unique = true, length = 30)
    private String employeeCode;

    @Column(nullable = false, length = 80)
    private String designation;

    @Column(name = "max_weekly_hours", nullable = false)
    @Builder.Default
    private Integer maxWeeklyHours = 18;

    @Column(name = "max_consecutive_hours", nullable = false)
    @Builder.Default
    private Integer maxConsecutiveHours = 3;

    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(
        name = "faculty_course_qualifications",
        joinColumns = @JoinColumn(name = "faculty_id"),
        inverseJoinColumns = @JoinColumn(name = "course_id")
    )
    @Builder.Default
    private Set<Course> qualifiedCourses = new HashSet<>();
}
