package com.university.timetable_system.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "courses")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Course {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "department_id", nullable = false)
    private Department department;

    @Column(nullable = false, unique = true, length = 20)
    private String code;

    @Column(nullable = false, length = 150)
    private String title;

    @Column(nullable = false)
    @Builder.Default
    private Integer credits = 3;

    @Column(name = "difficulty_level", nullable = false)
    @Builder.Default
    private Integer difficultyLevel = 3;

    @Column(name = "is_elective", nullable = false)
    @Builder.Default
    private Boolean isElective = false;
}
