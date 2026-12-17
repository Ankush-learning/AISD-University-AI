package com.university.timetable_system;

import com.university.timetable_system.controller.FacultyController;
import com.university.timetable_system.controller.ReallocationController;
import com.university.timetable_system.controller.TimetableController;
import com.university.timetable_system.dto.AuthDtos.AuthResponse;
import com.university.timetable_system.dto.AuthDtos.RegisterRequest;
import com.university.timetable_system.dto.TimetableDtos.*;
import com.university.timetable_system.entity.*;
import com.university.timetable_system.exception.GlobalExceptionHandler;
import com.university.timetable_system.repository.*;
import com.university.timetable_system.security.DepartmentAccessGuard;
import com.university.timetable_system.security.JwtService;
import com.university.timetable_system.service.AgentService;
import com.university.timetable_system.service.AuthService;
import com.university.timetable_system.service.ReallocationService;
import com.university.timetable_system.service.TimetableService;
import com.university.timetable_system.service.factory.TimetableVersionFactory;
import com.university.timetable_system.service.strategy.SchedulingStrategy;
import com.university.timetable_system.validation.TimetableConflictValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class SecurityHardeningTest {

    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private SectionRepository sectionRepository;
    @Mock private FacultyRepository facultyRepository;
    @Mock private TimeSlotRepository timeSlotRepository;
    @Mock private FacultyAvailabilityRepository availabilityRepository;
    @Mock private FacultyPreferenceRepository preferenceRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private AuthenticationManager authenticationManager;
    @Mock private AgentAuditLogRepository auditLogRepository;
    @Mock private TimetableRepository timetableRepository;
    @Mock private TimetableEntryRepository entryRepository;
    @Mock private EntrySlotRepository entrySlotRepository;
    @Mock private TimetableVersionRepository versionRepository;
    @Mock private SemesterRepository semesterRepository;
    @Mock private CourseOfferingRepository offeringRepository;
    @Mock private ElectiveGroupRepository electiveGroupRepository;
    @Mock private RoomRepository roomRepository;
    @Mock private SchedulingConstraintRepository constraintRepository;
    @Mock private ReallocationRequestRepository reallocationRepository;
    @Mock private SchedulingStrategy schedulingStrategy;
    @Mock private TimetableConflictValidator conflictValidator;
    @Mock private TimetableVersionFactory versionFactory;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private RestTemplate restTemplate;

    private DepartmentAccessGuard departmentAccessGuard;
    private JwtService jwtService;
    private AuthService authService;
    private FacultyController facultyController;
    private TimetableService timetableService;
    private ReallocationService reallocationService;
    private AgentService agentService;

    @BeforeEach
    void setUp() {
        departmentAccessGuard = new DepartmentAccessGuard(userRepository);
        jwtService = new JwtService("TestOnlyJwtSigningKey_AtLeast32BytesLong_2026!", 3600000L);
        authService = new AuthService(
                userRepository, roleRepository, departmentRepository, sectionRepository,
                facultyRepository, passwordEncoder, jwtService, authenticationManager);
        facultyController = new FacultyController(
                facultyRepository, userRepository, roleRepository, departmentRepository,
                timeSlotRepository, availabilityRepository, preferenceRepository, passwordEncoder);
        timetableService = new TimetableService(
                timetableRepository, entryRepository, entrySlotRepository, versionRepository,
                departmentRepository, semesterRepository, sectionRepository, facultyRepository,
                offeringRepository, electiveGroupRepository, roomRepository, timeSlotRepository,
                availabilityRepository, preferenceRepository, constraintRepository, userRepository,
                schedulingStrategy, conflictValidator, versionFactory, eventPublisher, departmentAccessGuard, null);
        reallocationService = new ReallocationService(
                timetableRepository, entryRepository, entrySlotRepository, facultyRepository,
                availabilityRepository, roomRepository, timeSlotRepository, userRepository,
                reallocationRepository, timetableService, conflictValidator, eventPublisher,
                restTemplate, departmentAccessGuard);
        agentService = new AgentService(
                auditLogRepository, timetableRepository, entryRepository, entrySlotRepository,
                departmentRepository, semesterRepository, userRepository, timetableService,
                reallocationService, restTemplate, new ObjectMapper(), departmentAccessGuard);
    }

    @Test
    void publicRegistrationAsAdminIsRejected() {
        RegisterRequest adminReq = new RegisterRequest(
                "evil@university.edu", "secret123", "Evil Admin", "ADMIN", 1L, null);
        assertThrows(AccessDeniedException.class, () -> authService.register(adminReq));
        verify(userRepository, never()).save(any());

        RegisterRequest hodReq = new RegisterRequest(
                "evil.hod@university.edu", "secret123", "Evil HOD", "HOD", 1L, null);
        assertThrows(AccessDeniedException.class, () -> authService.register(hodReq));

        RegisterRequest facReq = new RegisterRequest(
                "evil.fac@university.edu", "secret123", "Evil Faculty", "FACULTY", 1L, null);
        assertThrows(AccessDeniedException.class, () -> authService.register(facReq));
    }

    @Test
    void publicRegistrationWithOmittedOrStudentRoleCreatesStudentOnly() {
        Role studentRole = Role.builder().id(4L).name("STUDENT").build();
        when(userRepository.existsByEmail("new.student@university.edu")).thenReturn(false);
        when(roleRepository.findByName("STUDENT")).thenReturn(Optional.of(studentRole));
        when(passwordEncoder.encode("secret123")).thenReturn("$2a$10$hash");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(99L);
            return u;
        });

        RegisterRequest req = new RegisterRequest(
                "new.student@university.edu", "secret123", "New Student", null, null, null);
        AuthResponse res = authService.register(req);

        assertEquals("STUDENT", res.getRole());
        assertNull(res.getFacultyId());
        assertNotNull(res.getToken());
    }

    @Test
    void jwtServiceRejectsBlankOrShortSecret() {
        assertThrows(IllegalStateException.class, () -> new JwtService("", 3600000L));
        assertThrows(IllegalStateException.class, () -> new JwtService("   ", 3600000L));
        assertThrows(IllegalStateException.class, () -> new JwtService("too-short-secret", 3600000L));
    }

    @Test
    void studentCannotEditFacultyAvailabilityOrPreferences() {
        User ownerUser = User.builder().id(4L).email("f.sharma@university.edu").fullName("Prof. Sharma").build();
        Faculty targetFaculty = Faculty.builder().id(1L).user(ownerUser).employeeCode("FAC-1").build();
        when(facultyRepository.findById(1L)).thenReturn(Optional.of(targetFaculty));

        Authentication studentAuth = new UsernamePasswordAuthenticationToken(
                "student@university.edu", null, List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));

        assertThrows(AccessDeniedException.class,
                () -> facultyController.updateAvailability(1L, List.of(), studentAuth));
        assertThrows(AccessDeniedException.class,
                () -> facultyController.updatePreferences(1L, List.of(), studentAuth));
    }

    @Test
    void facultyCannotEditAnotherFacultyAvailabilityOrPreferences_ownerAndAdminAllowed() {
        User ownerUser = User.builder().id(4L).email("f.sharma@university.edu").fullName("Prof. Sharma").build();
        Faculty targetFaculty = Faculty.builder().id(1L).user(ownerUser).employeeCode("FAC-1").build();
        when(facultyRepository.findById(1L)).thenReturn(Optional.of(targetFaculty));

        Authentication otherFacultyAuth = new UsernamePasswordAuthenticationToken(
                "f.other@university.edu", null, List.of(new SimpleGrantedAuthority("ROLE_FACULTY")));
        Authentication ownerAuth = new UsernamePasswordAuthenticationToken(
                "f.sharma@university.edu", null, List.of(new SimpleGrantedAuthority("ROLE_FACULTY")));
        Authentication adminAuth = new UsernamePasswordAuthenticationToken(
                "admin@university.edu", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        assertThrows(AccessDeniedException.class,
                () -> facultyController.updateAvailability(1L, List.of(), otherFacultyAuth));
        assertThrows(AccessDeniedException.class,
                () -> facultyController.updatePreferences(1L, List.of(), otherFacultyAuth));

        assertDoesNotThrow(() -> facultyController.updateAvailability(1L, List.of(), ownerAuth));
        assertDoesNotThrow(() -> facultyController.updatePreferences(1L, List.of(), ownerAuth));
        assertDoesNotThrow(() -> facultyController.updateAvailability(1L, List.of(), adminAuth));
        assertDoesNotThrow(() -> facultyController.updatePreferences(1L, List.of(), adminAuth));
    }

    @Test
    void hodCannotRunApproveOrRejectAgentActionsForAnotherDepartment() {
        Department cse = Department.builder().id(1L).code("CSE").name("CSE").build();
        Department ece = Department.builder().id(2L).code("ECE").name("ECE").build();
        Semester sem = Semester.builder().id(1L).name("Sem 1").build();
        Role hodRole = Role.builder().id(2L).name("HOD").build();
        User cseHod = User.builder().id(2L).email("hod.cse@university.edu").role(hodRole).department(cse).build();
        Timetable eceTimetable = Timetable.builder().id(10L).department(ece).semester(sem).name("ECE TT").build();

        when(userRepository.findByEmail("hod.cse@university.edu")).thenReturn(Optional.of(cseHod));
        when(departmentRepository.findById(2L)).thenReturn(Optional.of(ece));
        when(semesterRepository.findById(1L)).thenReturn(Optional.of(sem));
        when(timetableRepository.findById(10L)).thenReturn(Optional.of(eceTimetable));

        assertThrows(AccessDeniedException.class, () -> agentService.execute(
                Map.of("prompt", "Generate ECE timetable", "departmentId", 2L, "semesterId", 1L),
                "hod.cse@university.edu"));
        assertThrows(AccessDeniedException.class, () -> agentService.execute(
                Map.of("prompt", "Check ECE timetable", "timetableId", 10L),
                "hod.cse@university.edu"));

        AgentAuditLog eceRun = AgentAuditLog.builder()
                .runId("AGT-ECE1")
                .status("AWAITING_HUMAN_APPROVAL")
                .timetableId(10L)
                .proposedActionType("APPLY_REALLOCATION")
                .proposedActionPayload("{\"timetableId\":10,\"departmentId\":2}")
                .build();
        when(auditLogRepository.findByRunId("AGT-ECE1")).thenReturn(Optional.of(eceRun));

        assertThrows(AccessDeniedException.class,
                () -> agentService.approveRun("AGT-ECE1", "ok", "hod.cse@university.edu"));
        assertThrows(AccessDeniedException.class,
                () -> agentService.rejectRun("AGT-ECE1", "no", "hod.cse@university.edu"));

        verify(restTemplate, never()).postForObject(anyString(), any(), any());
    }

    @Test
    void hodGets403OnNormalEndpointsForAnotherDepartment() throws Exception {
        Department cse = Department.builder().id(1L).code("CSE").name("CSE").build();
        Department ece = Department.builder().id(2L).code("ECE").name("ECE").build();
        Semester sem = Semester.builder().id(1L).name("Sem 1").build();
        Role hodRole = Role.builder().id(2L).name("HOD").build();
        User cseHod = User.builder().id(2L).email("hod.cse@university.edu").role(hodRole).department(cse).build();
        Timetable eceTimetable = Timetable.builder().id(10L).department(ece).semester(sem).name("ECE TT").build();

        when(userRepository.findByEmail("hod.cse@university.edu")).thenReturn(Optional.of(cseHod));
        when(departmentRepository.findById(2L)).thenReturn(Optional.of(ece));
        when(semesterRepository.findById(1L)).thenReturn(Optional.of(sem));
        when(timetableRepository.findById(10L)).thenReturn(Optional.of(eceTimetable));

        TimetableController ttController = new TimetableController(timetableService);
        ReallocationController reallocController = new ReallocationController(
                reallocationService, electiveGroupRepository, departmentRepository,
                semesterRepository, sectionRepository, offeringRepository);

        MockMvc mvc = MockMvcBuilders
                .standaloneSetup(ttController, reallocController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        Authentication hodAuth = new UsernamePasswordAuthenticationToken(
                "hod.cse@university.edu", null, List.of(new SimpleGrantedAuthority("ROLE_HOD")));

        // 1. generate
        mvc.perform(post("/api/timetables/generate")
                        .principal(hodAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"departmentId\":2,\"semesterId\":1,\"name\":\"ECE\"}"))
                .andExpect(status().isForbidden());

        // 2. regenerate
        mvc.perform(post("/api/timetables/10/regenerate")
                        .principal(hodAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"timeLimitSeconds\":20}"))
                .andExpect(status().isForbidden());

        // 3. review
        mvc.perform(post("/api/timetables/10/review")
                        .principal(hodAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"APPROVE\",\"comments\":\"cross-dept\"}"))
                .andExpect(status().isForbidden());

        // 4. reallocate recommend
        mvc.perform(post("/api/timetables/10/reallocate/recommend")
                        .principal(hodAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"disruptionType\":\"FACULTY_LEAVE\",\"affectedFacultyId\":7}"))
                .andExpect(status().isForbidden());

        // 5. reallocate apply
        mvc.perform(post("/api/timetables/10/reallocate/apply")
                        .principal(hodAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entryId\":1,\"disruptionType\":\"FACULTY_LEAVE\",\"strategy\":\"SUBSTITUTE_FACULTY\"}"))
                .andExpect(status().isForbidden());

        verify(schedulingStrategy, never()).solve(any());
        verify(restTemplate, never()).postForObject(anyString(), any(), any());
    }

    @Test
    void appConfigRestTemplateRequiresInternalTokenAndSendsHeader() throws Exception {
        com.university.timetable_system.config.AppConfig appConfig = new com.university.timetable_system.config.AppConfig();
        assertThrows(IllegalStateException.class, () -> appConfig.restTemplate(5000, 60000, ""));
        assertThrows(IllegalStateException.class, () -> appConfig.restTemplate(5000, 60000, "   "));

        RestTemplate configured = appConfig.restTemplate(5000, 60000, "secret-internal-token-123");
        org.springframework.test.web.client.MockRestServiceServer server =
                org.springframework.test.web.client.MockRestServiceServer.bindTo(configured).build();
        server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo("http://localhost:8001/api/v1/test"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-Internal-Token", "secret-internal-token-123"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        String body = configured.getForObject("http://localhost:8001/api/v1/test", String.class);
        assertTrue(body.contains("ok"));
        server.verify();
    }

    @Test
    void expiredAgentProposalIsRejectedAsStale() {
        Role adminRole = Role.builder().id(1L).name("ADMIN").build();
        User admin = User.builder().id(1L).email("admin@university.edu").role(adminRole).build();
        AgentAuditLog expiredRun = AgentAuditLog.builder()
                .runId("AGT-EXP1")
                .workflowType("DISRUPTION_RECOVERY")
                .status("AWAITING_HUMAN_APPROVAL")
                .departmentId(1L)
                .proposedActionType("PUBLISH_TIMETABLE")
                .proposedActionPayload("{\"timetableId\":1,\"departmentId\":1}")
                .createdAt(java.time.LocalDateTime.now().minusHours(48))
                .build();

        when(auditLogRepository.findByRunId("AGT-EXP1")).thenReturn(Optional.of(expiredRun));
        when(userRepository.findByEmail("admin@university.edu")).thenReturn(Optional.of(admin));

        assertThrows(com.university.timetable_system.exception.StaleApprovalException.class,
                () -> agentService.approveRun("AGT-EXP1", "late approval", "admin@university.edu"));
        assertEquals("REJECTED_STALE", expiredRun.getStatus());
    }
}
