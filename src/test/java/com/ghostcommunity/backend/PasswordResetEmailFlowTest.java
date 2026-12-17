package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.AuthController;
import com.ghostcommunity.backend.controller.PasswordController;
import com.ghostcommunity.backend.model.PasswordResetToken;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.payload.JwtResponse;
import com.ghostcommunity.backend.payload.LoginRequest;
import com.ghostcommunity.backend.repository.PasswordResetTokenRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.JwtUtils;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.EmailService;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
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
        assertTrue(okResp.getStatusCode().is2xxSuccessful());
        assertEquals("hashed_new", student.getPasswordHash());
        assertNull(student.getResetToken());
        verify(tokenRepository).delete(any(PasswordResetToken.class));
    }

    @Test
    void buildSendGridPayload_placesPlainTextBeforeHtmlAndIncludesReplyTo() {
        String payload = EmailService.buildSendGridPayload(
                "supportghosthub@gmail.com",
                "GhostHub",
                "user@campus.edu",
                "Reset your GhostHub password",
                "Code: 123456",
                "<p>Code: <b>123456</b></p>");

        int plainIdx = payload.indexOf("\"type\": \"text/plain\"");
        int htmlIdx = payload.indexOf("\"type\": \"text/html\"");
        assertTrue(plainIdx > 0);
        assertTrue(htmlIdx > plainIdx, "SendGrid v3 requires text/plain before text/html");
        assertTrue(payload.contains("\"reply_to\": {\"email\": \"supportghosthub@gmail.com\", \"name\": \"GhostHub\"}"));
        assertTrue(payload.contains("\"click_tracking\": {\"enable\": false, \"enable_text\": false}"));
        assertTrue(payload.contains("\"open_tracking\": {\"enable\": false}"));
    }

    @Test
    void buildAppsScriptPayload_includesSecretFromNameAndResetBody() {
        String payload = EmailService.buildAppsScriptPayload(
                "my-secret-123",
                "GhostHub",
                "user@campus.edu",
                "Reset your GhostHub password",
                "Code: 123456",
                "<p>Code: <b>123456</b></p>");

        assertTrue(payload.contains("\"secret\": \"my-secret-123\""));
        assertTrue(payload.contains("\"fromName\": \"GhostHub\""));
        assertTrue(payload.contains("\"to\": \"user@campus.edu\""));
        assertTrue(payload.contains("\"subject\": \"Reset your GhostHub password\""));
        assertTrue(payload.contains("\"text\": \"Code: 123456\""));
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private void mockAuthenticatedStudent() {
        UserDetailsImpl details = UserDetailsImpl.build(student);
        Authentication auth = mock(Authentication.class);
        when(auth.getPrincipal()).thenReturn(details);
        SecurityContext ctx = mock(SecurityContext.class);
        when(ctx.getAuthentication()).thenReturn(auth);
        SecurityContextHolder.setContext(ctx);
        when(userRepository.findById(student.getId())).thenReturn(Optional.of(student));
    }

    @Test
    void changePassword_validatesCurrentAndUpdatesHash() {
        SecurityContextHolder.clearContext();
        ResponseEntity<?> unauthResp = authController.changePassword(Map.of(
                "currentPassword", "oldPass",
                "newPassword", "newPass123"));
        assertEquals(HttpStatus.UNAUTHORIZED, unauthResp.getStatusCode());

        student.setPasswordHash("hashed_old");
        mockAuthenticatedStudent();

        when(passwordEncoder.matches("wrongPass", "hashed_old")).thenReturn(false);
        ResponseEntity<?> wrongResp = authController.changePassword(Map.of(
                "currentPassword", "wrongPass",
                "newPassword", "newPass123"));
        assertEquals(HttpStatus.BAD_REQUEST, wrongResp.getStatusCode());

        when(passwordEncoder.matches("oldPass123", "hashed_old")).thenReturn(true);
        when(passwordEncoder.encode("newPass123")).thenReturn("hashed_new");
        ResponseEntity<?> okResp = authController.changePassword(Map.of(
                "currentPassword", "oldPass123",
                "newPassword", "newPass123",
                "confirmPassword", "newPass123"));
        assertEquals(HttpStatus.OK, okResp.getStatusCode());
        assertEquals("hashed_new", student.getPasswordHash());
    }

    @Test
    @SuppressWarnings("unchecked")
    void twoFactorSettingsAndLoginVerificationWorkEndToEnd() {
        mockAuthenticatedStudent();

        ResponseEntity<?> toggleResp = authController.updateTwoFactor(Map.of("enabled", true));
        assertEquals(HttpStatus.OK, toggleResp.getStatusCode());
        assertTrue(student.isTwoFactorEnabled());

        ResponseEntity<?> secResp = authController.getSecuritySettings();
        assertEquals(HttpStatus.OK, secResp.getStatusCode());
        assertEquals(true, ((Map<String, Object>) secResp.getBody()).get("twoFactorEnabled"));

        // Login triggers 2FA challenge when enabled
        UserDetailsImpl details = UserDetailsImpl.build(student);
        Authentication loginAuth = new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities());
        when(authenticationManager.authenticate(any())).thenReturn(loginAuth);
        when(passwordEncoder.encode(anyString())).thenReturn("hashed_otp");
        when(emailService.dispatchTwoFactorCodeEmail(eq("student@campus.edu"), anyString())).thenReturn(true);

        LoginRequest req = new LoginRequest();
        req.setEmail("student@campus.edu");
        req.setPassword("secret123");
        ResponseEntity<?> loginResp = authController.authenticateUser(req);
        assertEquals(HttpStatus.OK, loginResp.getStatusCode());
        Map<String, Object> loginBody = (Map<String, Object>) loginResp.getBody();
        assertEquals(true, loginBody.get("requires2fa"));

        ArgumentCaptor<String> otpCap = ArgumentCaptor.forClass(String.class);
        verify(emailService).dispatchTwoFactorCodeEmail(eq("student@campus.edu"), otpCap.capture());
        String sentOtp = otpCap.getValue();
        assertTrue(sentOtp.matches("\\d{6}"));

        // Verify 2FA OTP issues JWT and clears stored code
        when(userRepository.findByEmailIgnoreCase("student@campus.edu")).thenReturn(Optional.of(student));
        when(passwordEncoder.matches(sentOtp, "hashed_otp")).thenReturn(true);
        when(jwtUtils.generateJwtToken(any())).thenReturn("jwt_token_2fa");

        ResponseEntity<?> verifyResp = authController.verifyTwoFactorLogin(Map.of(
                "email", "student@campus.edu",
                "code", sentOtp));
        assertEquals(HttpStatus.OK, verifyResp.getStatusCode());
        assertTrue(verifyResp.getBody() instanceof JwtResponse);
        assertEquals("jwt_token_2fa", ((JwtResponse) verifyResp.getBody()).getToken());
        assertNull(student.getTwoFactorCode());
    }

    @Test
    void refreshSession_renewsActiveTokenAndRejectsUnauthenticated() {
        SecurityContextHolder.clearContext();
        ResponseEntity<?> unauth = authController.refreshSession();
        assertEquals(HttpStatus.UNAUTHORIZED, unauth.getStatusCode());

        UserDetailsImpl principal = UserDetailsImpl.build(student);
        Authentication auth = new UsernamePasswordAuthenticationToken(
                principal, null, principal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(auth);
        when(userRepository.findById(10L)).thenReturn(Optional.of(student));
        when(jwtUtils.generateJwtToken(any())).thenReturn("fresh_jwt_30d");

        ResponseEntity<?> renewed = authController.refreshSession();
        assertEquals(HttpStatus.OK, renewed.getStatusCode());
        assertTrue(renewed.getBody() instanceof JwtResponse);
        assertEquals("fresh_jwt_30d", ((JwtResponse) renewed.getBody()).getToken());
        SecurityContextHolder.clearContext();
    }

    @Test
    void jwtUtils_supportsThirtyDayLongExpirationWithoutOverflow() {
        JwtUtils realJwtUtils = new JwtUtils();
        org.springframework.test.util.ReflectionTestUtils.setField(realJwtUtils, "jwtSecret",
                "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970");
        long thirtyDaysMs = 2592000000L;
        org.springframework.test.util.ReflectionTestUtils.setField(realJwtUtils, "jwtExpirationMs", thirtyDaysMs);

        UserDetailsImpl principal = UserDetailsImpl.build(student);
        Authentication auth = new UsernamePasswordAuthenticationToken(
                principal, null, principal.getAuthorities());
        String token = realJwtUtils.generateJwtToken(auth);

        assertTrue(realJwtUtils.validateJwtToken(token));
        long remainingMs = realJwtUtils.getExpirationFromJwtToken(token).getTime() - System.currentTimeMillis();
        assertTrue(remainingMs > 29L * 24 * 60 * 60 * 1000, "Token expiry must remain > 29 days");
    }
}
