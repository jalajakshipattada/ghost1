package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.ProfileController;
import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

class ProfileAccountTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private Authentication authentication;

    @Mock
    private SecurityContext securityContext;

    @InjectMocks
    private ProfileController profileController;

    private User testUser;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        testUser = User.builder()
                .id(999L)
                .email("testuser@college.edu")
                .realName("Test User")
                .ghostName("TestGhost")
                .college(College.builder().id(1L).name("Canara").build())
                .build();

        UserDetailsImpl userDetails = UserDetailsImpl.build(testUser);
        when(securityContext.getAuthentication()).thenReturn(authentication);
        when(authentication.getPrincipal()).thenReturn(userDetails);
        SecurityContextHolder.setContext(securityContext);
    }

    @Test
    void testDeleteMyAccount_Success() {
        ResponseEntity<?> response = profileController.deleteMyAccount();
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getBody() instanceof Map);
        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertEquals("Account deleted successfully", body.get("message"));

        // Verify key cascades were executed
        verify(jdbcTemplate, atLeastOnce()).execute(contains("DELETE FROM message_reactions WHERE user_id = 999"));
        verify(jdbcTemplate, atLeastOnce()).execute(contains("DELETE FROM posts WHERE author_id = 999"));
        verify(jdbcTemplate, atLeastOnce()).execute(contains("DELETE FROM direct_messages WHERE sender_id = 999 OR receiver_id = 999"));
        verify(jdbcTemplate, atLeastOnce()).execute(contains("DELETE FROM app_notifications WHERE recipient_id = 999"));
        verify(jdbcTemplate, atLeastOnce()).execute(contains("DELETE FROM users WHERE id = 999"));
    }

    @Test
    void testDeleteMyAccount_Unauthorized() {
        when(securityContext.getAuthentication()).thenReturn(null);
        ResponseEntity<?> response = profileController.deleteMyAccount();
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        verify(jdbcTemplate, never()).execute(anyString());
    }

    @Test
    void testUpdateProfile_AllowsDuplicateRealNameAndEnforcesUniqueGhostName() {
        when(userRepository.findById(999L)).thenReturn(Optional.of(testUser));

        // 1. Real name update succeeds even if another user already has the same name ("Chirag")
        ResponseEntity<?> realResp = profileController.updateProfile(Map.of("realName", "Chirag"));
        assertEquals(HttpStatus.OK, realResp.getStatusCode());
        assertEquals("Chirag", testUser.getRealName());

        // 2. Ghost name taken by another user in the same college is rejected
        User otherStudent = User.builder().id(555L).ghostName("ShadowFox").build();
        when(userRepository.findByGhostNameIgnoreCaseAndCollegeId("ShadowFox", 1L))
                .thenReturn(Optional.of(otherStudent));
        ResponseEntity<?> conflictResp = profileController.updateProfile(Map.of("ghostName", "@ShadowFox"));
        assertEquals(HttpStatus.BAD_REQUEST, conflictResp.getStatusCode());
        assertEquals("TestGhost", testUser.getGhostName());

        // 3. Unique Ghost name succeeds and strips '@'
        when(userRepository.findByGhostNameIgnoreCaseAndCollegeId("NeonWolf", 1L))
                .thenReturn(Optional.empty());
        when(userRepository.findByGhostNameAndCollegeId("NeonWolf", 1L))
                .thenReturn(Optional.empty());
        ResponseEntity<?> okResp = profileController.updateProfile(Map.of("ghostName", "@NeonWolf"));
        assertEquals(HttpStatus.OK, okResp.getStatusCode());
        assertEquals("NeonWolf", testUser.getGhostName());
    }
}
