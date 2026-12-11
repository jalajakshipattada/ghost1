package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.AdminController;
import com.ghostcommunity.backend.controller.OnboardingController;
import com.ghostcommunity.backend.model.CollegeRequest;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.repository.*;
import com.ghostcommunity.backend.security.JwtUtils;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.PresenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CollegeRequestTest {

    @Mock private UserRepository userRepository;
    @Mock private CollegeRepository collegeRepository;
    @Mock private SectionRepository sectionRepository;
    @Mock private MessageRepository messageRepository;
    @Mock private PresenceService presenceService;
    @Mock private SectionReadRepository sectionReadRepository;
    @Mock private CollegeRequestRepository collegeRequestRepository;

    @Mock private ReportRepository reportRepository;
    @Mock private DirectMessageRepository directMessageRepository;
    @Mock private CollegeChipRepository collegeChipRepository;
    @Mock private MessageReactionRepository messageReactionRepository;
    @Mock private PostRepository postRepository;
    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private JwtUtils jwtUtils;
    @Mock private JdbcTemplate jdbcTemplate;

    @Mock private Authentication authentication;
    @Mock private SecurityContext securityContext;

    private OnboardingController onboardingController;
    private AdminController adminController;
    private User adminUser;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        onboardingController = new OnboardingController(
                userRepository,
                collegeRepository,
                sectionRepository,
                messageRepository,
                presenceService,
                sectionReadRepository,
                collegeRequestRepository
        );
        adminController = new AdminController(
                userRepository,
                reportRepository,
                messageRepository,
                directMessageRepository,
                collegeRepository,
                collegeChipRepository,
                sectionRepository,
                sectionReadRepository,
                messageReactionRepository,
                postRepository,
                collegeRequestRepository,
                messagingTemplate,
                jwtUtils,
                jdbcTemplate
        );
        adminUser = User.builder()
                .id(1L)
                .email("admin@campus.edu")
                .realName("Super Admin")
                .ghostName("AdminGhost")
                .isAdmin(true)
                .build();
    }

    @Test
    void testSubmitCollegeRequestValidatesRequiredFieldsAndSaves() {
        ResponseEntity<?> missingResp = onboardingController.submitCollegeRequest(Map.of(
                "collegeName", "MIT",
                "sectionName", "",
                "email", "a@b.com"
        ));
        assertEquals(HttpStatus.BAD_REQUEST, missingResp.getStatusCode());

        ResponseEntity<?> invalidEmailResp = onboardingController.submitCollegeRequest(Map.of(
                "collegeName", "MIT",
                "sectionName", "CSE",
                "email", "not-an-email"
        ));
        assertEquals(HttpStatus.BAD_REQUEST, invalidEmailResp.getStatusCode());

        when(collegeRequestRepository.save(any(CollegeRequest.class))).thenAnswer(inv -> {
            CollegeRequest r = inv.getArgument(0);
            r.setId(42L);
            return r;
        });

        ResponseEntity<?> okResp = onboardingController.submitCollegeRequest(Map.of(
                "collegeName", "NITK Surathkal",
                "sectionName", "CSD",
                "email", "chirag@campus.edu"
        ));
        assertEquals(HttpStatus.OK, okResp.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) okResp.getBody();
        assertNotNull(body);
        assertEquals(42L, body.get("id"));
        assertEquals(
                "Your College, Group, Institute, and Section will be available in 2 minutes. We will send an email once it is available.",
                body.get("message")
        );
    }

    @Test
    void testAdminListsAndDeletesCollegeRequests() {
        UserDetailsImpl principal = UserDetailsImpl.build(adminUser);
        when(authentication.getPrincipal()).thenReturn(principal);
        when(securityContext.getAuthentication()).thenReturn(authentication);
        SecurityContextHolder.setContext(securityContext);
        when(userRepository.findById(1L)).thenReturn(Optional.of(adminUser));

        CollegeRequest req = CollegeRequest.builder()
                .id(7L)
                .collegeName("St Joseph Engineering College")
                .sectionName("AI-ML")
                .email("student@sjec.edu")
                .createdAt(LocalDateTime.now())
                .build();
        when(collegeRequestRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(req));

        ResponseEntity<?> listResp = adminController.getCollegeRequests();
        assertEquals(HttpStatus.OK, listResp.getStatusCode());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) listResp.getBody();
        assertNotNull(rows);
        assertEquals(1, rows.size());
        assertEquals("St Joseph Engineering College", rows.get(0).get("collegeName"));
        assertEquals("AI-ML", rows.get(0).get("sectionName"));
        assertEquals("student@sjec.edu", rows.get(0).get("email"));

        ResponseEntity<?> delResp = adminController.deleteCollegeRequest(7L);
        assertEquals(HttpStatus.OK, delResp.getStatusCode());
        verify(collegeRequestRepository).deleteById(7L);
    }
}
