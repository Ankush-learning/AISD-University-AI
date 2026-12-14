package com.university.timetable_system.controller;

import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.ResourceNotFoundException;
import com.university.timetable_system.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AcademicController {

    private final DepartmentRepository departmentRepository;
    private final ProgramRepository programRepository;
    private final AcademicYearRepository academicYearRepository;
    private final SemesterRepository semesterRepository;
    private final SectionRepository sectionRepository;
    private final CourseRepository courseRepository;
    private final CourseOfferingRepository offeringRepository;
    private final FacultyRepository facultyRepository;
    private final RoomFeatureRepository roomFeatureRepository;

    // --- Departments ---
    @GetMapping("/departments")
    public List<Department> getDepartments() { return departmentRepository.findAll(); }

    @PostMapping("/departments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public Department createDepartment(@RequestBody Department d) { return departmentRepository.save(d); }

    @PutMapping("/departments/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Department updateDepartment(@PathVariable Long id, @RequestBody Department req) {
        Department d = departmentRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        d.setCode(req.getCode());
        d.setName(req.getName());
        d.setDescription(req.getDescription());
        return departmentRepository.save(d);
    }

    @DeleteMapping("/departments/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteDepartment(@PathVariable Long id) { departmentRepository.deleteById(id); }

    // --- Programs ---
    @GetMapping("/programs")
    public List<Program> getPrograms() { return programRepository.findAll(); }

    @PostMapping("/programs")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public Program createProgram(@RequestBody Map<String, Object> body) {
        Department dept = departmentRepository.findById(Long.valueOf(body.get("departmentId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        return programRepository.save(Program.builder()
                .department(dept)
                .code(body.get("code").toString())
                .name(body.get("name").toString())
                .degreeType(body.getOrDefault("degreeType", "B.Tech").toString())
                .durationYears(Integer.valueOf(body.getOrDefault("durationYears", 4).toString()))
                .build());
    }

    @DeleteMapping("/programs/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteProgram(@PathVariable Long id) { programRepository.deleteById(id); }

    // --- Academic Years & Semesters ---
    @GetMapping("/academic-years")
    public List<AcademicYear> getAcademicYears() { return academicYearRepository.findAll(); }

    @GetMapping("/semesters")
    public List<Semester> getSemesters() { return semesterRepository.findAll(); }

    @PostMapping("/semesters")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public Semester createSemester(@RequestBody Semester s) { return semesterRepository.save(s); }

    // --- Sections ---
    @GetMapping("/sections")
    public List<Section> getSections() { return sectionRepository.findAll(); }

    @PostMapping("/sections")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public Section createSection(@RequestBody Map<String, Object> body) {
        Program prog = programRepository.findById(Long.valueOf(body.get("programId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Program not found"));
        Semester sem = semesterRepository.findById(Long.valueOf(body.get("semesterId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Semester not found"));
        return sectionRepository.save(Section.builder()
                .program(prog)
                .semester(sem)
                .name(body.get("name").toString())
                .studentStrength(Integer.valueOf(body.get("studentStrength").toString()))
                .batchYear(Integer.valueOf(body.getOrDefault("batchYear", 2026).toString()))
                .build());
    }

    @DeleteMapping("/sections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteSection(@PathVariable Long id) { sectionRepository.deleteById(id); }

    // --- Courses ---
    @GetMapping("/courses")
    public List<Course> getCourses() { return courseRepository.findAll(); }

    @PostMapping("/courses")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public Course createCourse(@RequestBody Map<String, Object> body) {
        Department dept = departmentRepository.findById(Long.valueOf(body.get("departmentId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Department not found"));
        return courseRepository.save(Course.builder()
                .department(dept)
                .code(body.get("code").toString())
                .title(body.get("title").toString())
                .credits(Integer.valueOf(body.getOrDefault("credits", 4).toString()))
                .difficultyLevel(Integer.valueOf(body.getOrDefault("difficultyLevel", 3).toString()))
                .isElective(Boolean.valueOf(body.getOrDefault("isElective", false).toString()))
                .build());
    }

    @DeleteMapping("/courses/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteCourse(@PathVariable Long id) { courseRepository.deleteById(id); }

    // --- Course Offerings ---
    @GetMapping("/course-offerings")
    public List<CourseOffering> getCourseOfferings() { return offeringRepository.findAll(); }

    @PostMapping("/course-offerings")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    @SuppressWarnings("unchecked")
    public CourseOffering createCourseOffering(@RequestBody Map<String, Object> body) {
        Course course = courseRepository.findById(Long.valueOf(body.get("courseId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
        Section section = sectionRepository.findById(Long.valueOf(body.get("sectionId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Section not found"));
        Faculty faculty = facultyRepository.findById(Long.valueOf(body.get("facultyId").toString()))
                .orElseThrow(() -> new ResourceNotFoundException("Faculty not found"));

        Set<RoomFeature> reqFeats = new HashSet<>();
        if (body.get("requiredFeatureIds") instanceof List<?> ids) {
            for (Object idObj : ids) {
                roomFeatureRepository.findById(Long.valueOf(idObj.toString())).ifPresent(reqFeats::add);
            }
        }

        return offeringRepository.save(CourseOffering.builder()
                .course(course)
                .section(section)
                .faculty(faculty)
                .sessionsPerWeek(Integer.valueOf(body.getOrDefault("sessionsPerWeek", 3).toString()))
                .durationSlots(Integer.valueOf(body.getOrDefault("durationSlots", 1).toString()))
                .sessionType(body.getOrDefault("sessionType", "LECTURE").toString())
                .requiredRoomType(body.getOrDefault("requiredRoomType", "CLASSROOM").toString())
                .requiredFeatures(reqFeats)
                .build());
    }

    @DeleteMapping("/course-offerings/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void deleteCourseOffering(@PathVariable Long id) { offeringRepository.deleteById(id); }
}
