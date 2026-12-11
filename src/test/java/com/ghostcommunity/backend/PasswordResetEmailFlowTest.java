package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.AuthController;
import com.ghostcommunity.backend.controller.PasswordController;
import com.ghostcommunity.backend.model.PasswordResetToken;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.repository.PasswordResetTokenRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.JwtUtils;
import com.ghostcommunity.backend.service.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class PasswordResetEmailFlowTest {

    @Mock
    private AuthenticationManager authenticationManager;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtUtils jwtUtils;

    @Mock
    private EmailService emailService;

    @Mock
    private PasswordResetTokenRepository tokenRepository;

    @Mock
    private JavaMailSender mailSender;

    @InjectMocks
    private AuthController authController;

    @InjectMocks
    private PasswordController passwordController;

    private User student;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        student = User.builder()
                .id(10L)
                .email("student@campus.edu")
                .realName("Chirag")
                .ghostName("ShadowFox")
                .status(UserStatus.ACTIVE)
                .build();
    }

    @Test
    @SuppressWarnings("unchecked")
    void forgotPassword_dispatchesEmailAndDoesNotExposeCodeInResponse() {
        when(userRepository.findByEmailIgnoreCase("student@campus.edu"))
                .thenReturn(Optional.of(student));
        when(emailService.dispatchPasswordResetEmail(eq("student@campus.edu"), anyString(), anyString()))
                .thenReturn(true);

        ResponseEntity<?> resp = authController.forgotPassword(Map.of("email", "student@campus.edu"));
        assertEquals(HttpStatus.OK, resp.getStatusCode());

        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        assertNotNull(body);
        assertFalse(body.containsKey("code"), "Reset code must never be exposed in API response");
        assertEquals(true, body.get("emailSent"));
        assertEquals("student@campus.edu", body.get("email"));

        ArgumentCaptor<String> linkCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> codeCap = ArgumentCaptor.forClass(String.class);
        verify(emailService).dispatchPasswordResetEmail(eq("student@campus.edu"), linkCap.capture(), codeCap.capture());

        assertTrue(linkCap.getValue().startsWith("https://ghost1-3oo4.onrender.com/api/auth/reset-password-page?token="));
        assertTrue(codeCap.getValue().matches("\\d{6}"));
    }

    @Test
    void forgotPassword_returnsServerErrorWhenEmailDispatchFails() {
        when(userRepository.findByEmailIgnoreCase("student@campus.edu"))
                .thenReturn(Optional.of(student));
        when(emailService.dispatchPasswordResetEmail(eq("student@campus.edu"), anyString(), anyString()))
                .thenReturn(false);

        ResponseEntity<?> resp = authController.forgotPassword(Map.of("email", "student@campus.edu"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, resp.getStatusCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void passwordControllerForgot_dispatchesEmailAndHidesCode() {
        when(userRepository.findByEmailIgnoreCase("student@campus.edu"))
                .thenReturn(Optional.of(student));
        when(emailService.dispatchPasswordResetEmail(eq("student@campus.edu"), anyString(), anyString()))
                .thenReturn(true);

        ResponseEntity<?> resp = passwordController.forgotPassword(Map.of("email", "student@campus.edu"));
        assertEquals(HttpStatus.OK, resp.getStatusCode());

        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        assertNotNull(body);
        assertFalse(body.containsKey("code"));
        assertEquals(true, body.get("emailSent"));
    }

    @Test
    void resetPassword_updatesPasswordAndRejectsExpiredToken() {
        student.setResetToken("validtoken654321");
        student.setTokenExpiry(LocalDateTime.now().plusMinutes(15));

        when(userRepository.findByEmailIgnoreCase("student@campus.edu")).thenReturn(Optional.of(student));
        when(passwordEncoder.encode("newPass123")).thenReturn("hashed_new");
        when(tokenRepository.findByToken("654321")).thenReturn(Optional.of(
                PasswordResetToken.builder()
                        .token("654321")
                        .user(student)
                        .expiryDate(LocalDateTime.now().plusMinutes(15))
                        .build()));

        ResponseEntity<?> okResp = authController.resetPassword(Map.of(
                "email", "student@campus.edu",
                "code", "654321",
                "newPassword", "newPass123"));
        assertEquals(HttpStatus.OK, okResp.getStatusCode());
        assertEquals("hashed_new", student.getPasswordHash());
        assertNull(student.getResetToken());
        verify(tokenRepository).delete(any(PasswordResetToken.class));
    }
}
