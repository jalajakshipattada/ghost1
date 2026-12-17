package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.payload.*;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.JwtUtils;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.EmailService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

@Slf4j
@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {
    private final AuthenticationManager authenticationManager;
    private final UserRepository userRepository;
    private final PasswordEncoder encoder;
    private final JwtUtils jwtUtils;
    private final EmailService emailService;
    private final com.ghostcommunity.backend.repository.PasswordResetTokenRepository tokenRepository;
    private final org.springframework.mail.javamail.JavaMailSender mailSender;

    @Value("${app.base-url:https://ghost1-3oo4.onrender.com}")
    private String appBaseUrl;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private volatile boolean hasExistingUsers = false;

    private String resolveAppBaseUrl() {
        if (appBaseUrl == null || appBaseUrl.isBlank()) {
            return "https://ghost1-3oo4.onrender.com";
        }
        return appBaseUrl.trim().replaceAll("/+$", "");
    }

    private JwtResponse buildJwtAuthResponse(User user, String jwt) {
        Long collegeId = user.getCollege() != null ? user.getCollege().getId() : null;
        String collegeName = user.getCollege() != null ? user.getCollege().getName() : null;
        String primarySection = user.getPrimarySection() != null ? user.getPrimarySection().getName() : null;

        JwtResponse resp = new JwtResponse(
                jwt,
                user.getId(),
                user.getEmail(),
                user.getStatus(),
                user.getGhostName(),
                user.isAdmin());
        resp.setCollegeId(collegeId);
        resp.setCollegeName(collegeName);
        resp.setPrimarySection(primarySection);
        resp.setRealName(user.getRealName());
        return resp;
    }

    private User resolveAuthenticatedUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserDetailsImpl userDetails)) {
            return null;
        }
        return userRepository.findById(userDetails.getId()).orElse(null);
    }

    @PostMapping("/login")
    public ResponseEntity<?> authenticateUser(@Valid @RequestBody LoginRequest loginRequest) {
        String cleanEmail = loginRequest.getEmail() != null ? loginRequest.getEmail().trim().toLowerCase() : "";
        try {
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(cleanEmail, loginRequest.getPassword()));

            UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
            User user = userRepository.findById(userDetails.getId()).orElseThrow();

            if (user.isTwoFactorEnabled()) {
                String otp = String.valueOf(100000 + SECURE_RANDOM.nextInt(900000));
                user.setTwoFactorCode(encoder.encode(otp));
                user.setTwoFactorExpiry(LocalDateTime.now().plusMinutes(10));
                userRepository.save(user);

                boolean sent = emailService.dispatchTwoFactorCodeEmail(user.getEmail(), otp);
                if (!sent) {
                    return ResponseEntity.status(500).body(Map.of(
                            "error", "Could not send 2FA verification code to your email right now."));
                }
                return ResponseEntity.ok(Map.of(
                        "requires2fa", true,
                        "email", user.getEmail(),
                        "message", "Verification code sent to " + user.getEmail()));
            }

            SecurityContextHolder.getContext().setAuthentication(authentication);
            String jwt = jwtUtils.generateJwtToken(authentication);
            return ResponseEntity.ok(buildJwtAuthResponse(user, jwt));
        } catch (BadCredentialsException e) {
            boolean emailExists = !cleanEmail.isEmpty()
                    && (userRepository.existsByEmail(cleanEmail)
                    || userRepository.findByEmailIgnoreCase(cleanEmail).isPresent());
            String msg = emailExists
                    ? "Incorrect password. Please try again or use Forgot Password."
                    : "No Ghost account found with this email. Please register first.";
            return ResponseEntity.status(401).body(Map.of("error", msg));
        } catch (DataAccessException e) {
            log.error("Database busy during login: {}", e.getMessage());
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Server is temporarily busy. Please try again in a few seconds."));
        } catch (Exception e) {
            log.error("Login failure: ", e);
            String msg = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage()
                    : "Unable to log in right now. Please try again.";
            return ResponseEntity.status(401).body(Map.of("error", msg));
        }
    }

    @PostMapping("/verify-2fa")
    public ResponseEntity<?> verifyTwoFactorLogin(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        String code = request.get("code");
        if (email == null || email.isBlank() || code == null || code.isBlank()) {
            return ResponseEntity.badRequest().body(new MessageResponse("Email and verification code are required."));
        }

        User user = userRepository.findByEmailIgnoreCase(email.trim()).orElse(null);
        if (user == null || user.getTwoFactorCode() == null || user.getTwoFactorExpiry() == null) {
            return ResponseEntity.status(401).body(new MessageResponse("Invalid or expired verification code."));
        }
        if (user.getTwoFactorExpiry().isBefore(LocalDateTime.now())) {
            user.setTwoFactorCode(null);
            user.setTwoFactorExpiry(null);
            userRepository.save(user);
            return ResponseEntity.status(401).body(new MessageResponse("Verification code expired. Please log in again."));
        }
        if (!encoder.matches(code.trim(), user.getTwoFactorCode())) {
            return ResponseEntity.status(401).body(new MessageResponse("Incorrect verification code."));
        }

        user.setTwoFactorCode(null);
        user.setTwoFactorExpiry(null);
        userRepository.save(user);

        UserDetailsImpl userDetails = UserDetailsImpl.build(user);
        Authentication auth = new UsernamePasswordAuthenticationToken(
                userDetails, null, userDetails.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(auth);
        String jwt = jwtUtils.generateJwtToken(auth);
        return ResponseEntity.ok(buildJwtAuthResponse(user, jwt));
    }

    /**
     * Silently issues a fresh 30-day JWT if the caller still holds a valid, active session.
     * Explicitly returns 401 if expired, invalid, or the user no longer exists.
     */
    @PostMapping("/refresh")
    public ResponseEntity<?> refreshSession() {
        User user = resolveAuthenticatedUser();
        if (user == null) {
            return ResponseEntity.status(401).body(Map.of(
                    "error", "Session expired. Please log in again."));
        }
        UserDetailsImpl userDetails = UserDetailsImpl.build(user);
        Authentication auth = new UsernamePasswordAuthenticationToken(
                userDetails, null, userDetails.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(auth);
        String freshJwt = jwtUtils.generateJwtToken(auth);
        return ResponseEntity.ok(buildJwtAuthResponse(user, freshJwt));
    }

    @PostMapping("/change-password")
    public ResponseEntity<?> changePassword(@RequestBody Map<String, String> request) {
        User user = resolveAuthenticatedUser();
        if (user == null) {
            return ResponseEntity.status(401).body(new MessageResponse("Authentication required."));
        }

        String currentPassword = request.get("currentPassword");
        String newPassword = request.get("newPassword");
        String confirmPassword = request.get("confirmPassword");

        if (currentPassword == null || currentPassword.isEmpty() || newPassword == null || newPassword.isEmpty()) {
            return ResponseEntity.badRequest().body(new MessageResponse("Current password and new password are required."));
        }
        if (!encoder.matches(currentPassword, user.getPasswordHash())) {
            return ResponseEntity.badRequest().body(new MessageResponse("Current password is incorrect."));
        }
        if (newPassword.length() < 6) {
            return ResponseEntity.badRequest().body(new MessageResponse("New password must be at least 6 characters long."));
        }
        if (confirmPassword != null && !newPassword.equals(confirmPassword)) {
            return ResponseEntity.badRequest().body(new MessageResponse("New passwords do not match."));
        }
        if (currentPassword.equals(newPassword)) {
            return ResponseEntity.badRequest().body(new MessageResponse("New password must be different from current password."));
        }

        user.setPasswordHash(encoder.encode(newPassword));
        user.setResetToken(null);
        user.setTokenExpiry(null);
        userRepository.save(user);
        return ResponseEntity.ok(new MessageResponse("Password updated successfully!"));
    }

    @GetMapping("/security")
    public ResponseEntity<?> getSecuritySettings() {
        User user = resolveAuthenticatedUser();
        if (user == null) {
            return ResponseEntity.status(401).body(new MessageResponse("Authentication required."));
        }
        return ResponseEntity.ok(Map.of(
                "twoFactorEnabled", user.isTwoFactorEnabled(),
                "email", user.getEmail() != null ? user.getEmail() : ""));
    }

    @RequestMapping(value = "/security/2fa", method = {RequestMethod.PUT, RequestMethod.POST})
    public ResponseEntity<?> updateTwoFactor(@RequestBody Map<String, Object> request) {
        User user = resolveAuthenticatedUser();
        if (user == null) {
            return ResponseEntity.status(401).body(new MessageResponse("Authentication required."));
        }
        Object rawEnabled = request.get("enabled");
        boolean enabled = rawEnabled instanceof Boolean
                ? (Boolean) rawEnabled
                : Boolean.parseBoolean(String.valueOf(rawEnabled));
        user.setTwoFactorEnabled(enabled);
        if (!enabled) {
            user.setTwoFactorCode(null);
            user.setTwoFactorExpiry(null);
        }
        userRepository.save(user);
        return ResponseEntity.ok(Map.of(
                "twoFactorEnabled", user.isTwoFactorEnabled(),
                "message", enabled
                        ? "Two-factor authentication enabled."
                        : "Two-factor authentication disabled."));
    }

    @PostMapping("/register")
    public ResponseEntity<?> registerUser(@Valid @RequestBody SignupRequest signUpRequest) {
        String cleanEmail = signUpRequest.getEmail().trim().toLowerCase();
        try {
            if (userRepository.existsByEmail(cleanEmail)
                    || userRepository.findByEmailIgnoreCase(cleanEmail).isPresent()) {
                return ResponseEntity
                        .badRequest()
                        .body(new MessageResponse("Error: Email is already in use!"));
            }

            // Create new user's account
            User user = new User();
            user.setEmail(cleanEmail);
            user.setPasswordHash(encoder.encode(signUpRequest.getPassword()));
            String reqRealName = signUpRequest.getRealName();
            if (reqRealName == null || reqRealName.trim().isEmpty() || reqRealName.trim().equalsIgnoreCase("Student")) {
                String prefix = cleanEmail.split("@")[0];
                reqRealName = prefix.substring(0, 1).toUpperCase() + prefix.substring(1);
            } else {
                reqRealName = reqRealName.trim();
            }
            user.setRealName(reqRealName);
            user.setTermsAccepted(true);
            user.setStatus(UserStatus.ONBOARDING_INCOMPLETE);
            if (!hasExistingUsers) {
                if (userRepository.count() == 0) {
                    user.setAdmin(true);
                }
                hasExistingUsers = true;
            }

            user = userRepository.save(user);

            // Send Welcome Greeting & Terms Email (Commented out: no Gmail sending)
            /*
            try {
                emailService.sendWelcomeRegistrationEmail(user.getEmail(), user.getRealName());
            } catch (Exception mailEx) {
                log.warn("Welcome email dispatch skipped: {}", mailEx.getMessage());
            }
            */
            log.info("User registered: {}. External email dispatch commented out.", user.getEmail());

            return ResponseEntity.ok(new MessageResponse("User registered successfully! Proceed to college selection."));
        } catch (DataIntegrityViolationException e) {
            return ResponseEntity
                    .badRequest()
                    .body(new MessageResponse("Error: Email is already in use!"));
        } catch (DataAccessException e) {
            log.error("Database busy during registration: {}", e.getMessage());
            return ResponseEntity.status(503).body(Map.of(
                    "error", "Server is temporarily busy. Please try again in a few seconds."));
        } catch (Exception e) {
            log.error("Registration failure: ", e);
            return ResponseEntity.status(500).body(Map.of(
                    "error", "Unable to complete registration right now. Please try again."));
        }
    }

    // POST /api/auth/forgot-password
    @PostMapping("/forgot-password")
    public ResponseEntity<?> forgotPassword(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        if (email == null || email.isBlank()) {
            return ResponseEntity.badRequest().body(new MessageResponse("Error: Registered college email is required."));
        }

        final String cleanEmail = email.trim();
        User user = userRepository.findByEmailIgnoreCase(cleanEmail)
                .or(() -> userRepository.findByEmail(cleanEmail))
                .orElse(null);

        if (user == null) {
            return ResponseEntity.badRequest().body(new MessageResponse("Error: No Ghost account found registered with " + cleanEmail));
        }

        // Generate 6-digit verification code securely
        String code = String.valueOf(100000 + SECURE_RANDOM.nextInt(900000));
        String token = UUID.randomUUID().toString().replace("-", "") + code;

        user.setResetToken(token);
        user.setTokenExpiry(LocalDateTime.now().plusMinutes(30));
        userRepository.save(user);

        // Also save into PasswordResetToken table for compatibility
        try {
            com.ghostcommunity.backend.model.PasswordResetToken prt = com.ghostcommunity.backend.model.PasswordResetToken.builder()
                    .token(code)
                    .user(user)
                    .expiryDate(LocalDateTime.now().plusMinutes(30))
                    .build();
            tokenRepository.save(prt);
        } catch (Exception ignored) {}

        String link = resolveAppBaseUrl() + "/api/auth/reset-password-page?token=" + token + "&code=" + code;
        boolean emailSent = emailService.dispatchPasswordResetEmail(user.getEmail(), link, code);
        if (!emailSent) {
            log.error("Failed to dispatch password reset email to {}", user.getEmail());
            return ResponseEntity.status(500).body(new MessageResponse(
                    "Could not send password reset email right now. Please try again shortly."));
        }

        Map<String, Object> responseData = new java.util.HashMap<>();
        responseData.put("email", user.getEmail());
        responseData.put("emailSent", true);
        responseData.put("message", "Password reset code and link sent to " + user.getEmail());
        return ResponseEntity.ok(responseData);
    }

    // POST /api/auth/reset-password
    @PostMapping("/reset-password")
    public ResponseEntity<?> resetPassword(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        String token = request.get("token");
        if (token == null || token.isBlank()) {
            token = request.get("code");
        }
        String newPassword = request.get("newPassword");

        if (token == null || token.isBlank() || newPassword == null || newPassword.length() < 6) {
            return ResponseEntity.badRequest().body(new MessageResponse("Error: Valid verification code/token and minimum 6 character password are required."));
        }

        final String cleanToken = token.trim();
        User user = null;

        // 1. If email is provided, lookup by email first
        if (email != null && !email.isBlank()) {
            user = userRepository.findByEmailIgnoreCase(email.trim()).orElse(null);
            if (user != null) {
                boolean matches = (user.getResetToken() != null &&
                        (user.getResetToken().equalsIgnoreCase(cleanToken) || user.getResetToken().endsWith(cleanToken)));
                if (!matches) {
                    var prt = tokenRepository.findByToken(cleanToken);
                    if (prt.isEmpty()
                            || !prt.get().getUser().getId().equals(user.getId())
                            || (prt.get().getExpiryDate() != null && prt.get().getExpiryDate().isBefore(LocalDateTime.now()))) {
                        user = null;
                    }
                }
            }
        }

        // 2. Lookup by resetToken directly
        if (user == null) {
            user = userRepository.findByResetToken(cleanToken).orElse(null);
        }

        // 3. Lookup in PasswordResetToken table
        if (user == null) {
            var prtOpt = tokenRepository.findByToken(cleanToken);
            if (prtOpt.isPresent() && prtOpt.get().getExpiryDate().isAfter(LocalDateTime.now())) {
                user = prtOpt.get().getUser();
            }
        }

        // 4. Fallback search through users
        if (user == null) {
            user = userRepository.findAll().stream()
                    .filter(u -> u.getResetToken() != null && (u.getResetToken().equalsIgnoreCase(cleanToken) || u.getResetToken().endsWith(cleanToken)))
                    .findFirst()
                    .orElse(null);
        }

        if (user == null) {
            return ResponseEntity.badRequest().body(new MessageResponse("Error: Invalid or expired reset code. Please check the code and try again."));
        }

        if (user.getTokenExpiry() != null && user.getTokenExpiry().isBefore(LocalDateTime.now())) {
            return ResponseEntity.badRequest().body(new MessageResponse("Error: Reset code has expired. Please request a new one."));
        }

        user.setPasswordHash(encoder.encode(newPassword));
        user.setResetToken(null);
        user.setTokenExpiry(null);
        userRepository.save(user);
        tokenRepository.findByToken(cleanToken).ifPresent(tokenRepository::delete);

        return ResponseEntity.ok(new MessageResponse("Password reset successfully! You can now log in."));
    }

    // GET /api/auth/reset-password-page?token=...&code=...
    @GetMapping(value = "/reset-password-page", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> resetPasswordPage(
            @RequestParam(required = false, defaultValue = "") String token,
            @RequestParam(required = false, defaultValue = "") String code) {

        String rawActive = !token.isBlank() ? token : code;
        String activeToken = rawActive.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");

        String html = "<!DOCTYPE html>"
                + "<html lang=\"en\">"
                + "<head>"
                + "<meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">"
                + "<title>Ghost - Reset Password</title>"
                + "<style>"
                + "body { background-color: #0c0b18; color: #ffffff; font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif; display: flex; justify-content: center; align-items: center; min-height: 100vh; margin: 0; padding: 20px; box-sizing: border-box; }"
                + ".card { background-color: #151426; border: 1px solid #26243c; border-radius: 24px; padding: 36px 28px; width: 100%; max-width: 420px; box-shadow: 0 20px 40px rgba(0,0,0,0.5); text-align: center; }"
                + ".logo { font-size: 48px; margin-bottom: 12px; }"
                + "h2 { margin: 0 0 8px 0; font-size: 24px; font-weight: 700; }"
                + "h2 span { background: linear-gradient(135deg, #818cf8, #c084fc); -webkit-background-clip: text; -webkit-text-fill-color: transparent; }"
                + "p { color: #9ca3af; font-size: 13px; margin: 0 0 28px 0; line-height: 1.5; }"
                + ".form-group { text-align: left; margin-bottom: 18px; }"
                + "label { display: block; font-size: 12px; color: #9ca3af; margin-bottom: 6px; font-weight: 500; }"
                + "input { width: 100%; box-sizing: border-box; background-color: #1e1d32; border: 1px solid #2e2c48; border-radius: 12px; padding: 14px 16px; color: #ffffff; font-size: 14px; outline: none; transition: border-color 0.2s; }"
                + "input:focus { border-color: #a855f7; }"
                + "button { width: 100%; background: linear-gradient(135deg, #8b5cf6, #a855f7, #6366f1); color: #ffffff; border: none; border-radius: 26px; padding: 15px; font-size: 15px; font-weight: 700; cursor: pointer; margin-top: 10px; box-shadow: 0 8px 20px rgba(168,85,247,0.3); transition: transform 0.1s; }"
                + "button:active { transform: scale(0.98); }"
                + ".error { color: #ef4444; font-size: 13px; margin-top: 14px; display: none; }"
                + ".success { color: #10b981; font-size: 14px; margin-top: 14px; display: none; }"
                + "</style>"
                + "</head>"
                + "<body>"
                + "<div class=\"card\">"
                + "<div class=\"logo\">👻</div>"
                + "<h2>Reset <span>Password</span></h2>"
                + "<p>Enter your new password below to regain access to your Ghost account.</p>"
                + "<form id=\"resetForm\" action=\"/api/auth/reset-password-submit\" method=\"POST\">"
                + "<input type=\"hidden\" name=\"token\" id=\"token\" value=\"" + activeToken + "\">"
                + "<div class=\"form-group\">"
                + "<label for=\"newPassword\">New Password</label>"
                + "<input type=\"password\" id=\"newPassword\" name=\"newPassword\" required minlength=\"6\" placeholder=\"Minimum 6 characters\">"
                + "</div>"
                + "<div class=\"form-group\">"
                + "<label for=\"confirmPassword\">Confirm New Password</label>"
                + "<input type=\"password\" id=\"confirmPassword\" name=\"confirmPassword\" required minlength=\"6\" placeholder=\"Re-enter new password\">"
                + "</div>"
                + "<button type=\"submit\">Reset Password &rarr;</button>"
                + "<div id=\"errorMsg\" class=\"error\">Passwords do not match!</div>"
                + "</form>"
                + "<script>"
                + "document.getElementById('resetForm').addEventListener('submit', function(e) {"
                + "  var p1 = document.getElementById('newPassword').value;"
                + "  var p2 = document.getElementById('confirmPassword').value;"
                + "  if (p1 !== p2) {"
                + "    e.preventDefault();"
                + "    var err = document.getElementById('errorMsg');"
                + "    err.textContent = 'Passwords do not match!';"
                + "    err.style.display = 'block';"
                + "  }"
                + "});"
                + "</script>"
                + "</div>"
                + "</body>"
                + "</html>";

        return ResponseEntity.ok(html);
    }

    // POST /api/auth/reset-password-submit (Browser form submission handler)
    @PostMapping(value = "/reset-password-submit", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE, produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> resetPasswordSubmit(@RequestParam String token, @RequestParam String newPassword) {
        final String cleanToken = token.trim();
        User user = userRepository.findByResetToken(cleanToken).orElse(null);
        if (user == null) {
            var prtOpt = tokenRepository.findByToken(cleanToken);
            if (prtOpt.isPresent() && prtOpt.get().getExpiryDate().isAfter(LocalDateTime.now())) {
                user = prtOpt.get().getUser();
            }
        }
        if (user == null) {
            user = userRepository.findAll().stream()
                    .filter(u -> u.getResetToken() != null && (u.getResetToken().equalsIgnoreCase(cleanToken) || u.getResetToken().endsWith(cleanToken)))
                    .findFirst()
                    .orElse(null);
        }

        if (user == null || (user.getTokenExpiry() != null && user.getTokenExpiry().isBefore(LocalDateTime.now()))) {
            String errorHtml = "<!DOCTYPE html><html><body style=\"background-color:#0c0b18;color:#fff;font-family:sans-serif;display:flex;justify-content:center;align-items:center;min-height:100vh;margin:0;padding:20px;\">"
                    + "<div style=\"background-color:#151426;border:1px solid #ef4444;border-radius:20px;padding:32px;max-width:400px;text-align:center;\">"
                    + "<div style=\"font-size:48px;\">⚠️</div>"
                    + "<h2 style=\"color:#ef4444;\">Invalid or Expired Link</h2>"
                    + "<p style=\"color:#9ca3af;font-size:14px;\">This password reset link is invalid or has expired. Please open the Ghost app and request a new reset link.</p>"
                    + "</div></body></html>";
            return ResponseEntity.badRequest().body(errorHtml);
        }

        user.setPasswordHash(encoder.encode(newPassword));
        user.setResetToken(null);
        user.setTokenExpiry(null);
        userRepository.save(user);
        tokenRepository.findByToken(cleanToken).ifPresent(tokenRepository::delete);

        String successHtml = "<!DOCTYPE html><html><body style=\"background-color:#0c0b18;color:#fff;font-family:sans-serif;display:flex;justify-content:center;align-items:center;min-height:100vh;margin:0;padding:20px;\">"
                + "<div style=\"background-color:#151426;border:1px solid #10b981;border-radius:24px;padding:36px 28px;max-width:400px;text-align:center;box-shadow:0 20px 40px rgba(0,0,0,0.5);\">"
                + "<div style=\"font-size:48px;margin-bottom:12px;\">🎉</div>"
                + "<h2 style=\"color:#10b981;margin:0 0 10px 0;\">Password Reset Successfully!</h2>"
                + "<p style=\"color:#9ca3af;font-size:14px;line-height:1.5;\">Your GhostHub password has been updated. You can now return to the Ghost mobile app and log in with your new password.</p>"
                + "<div style=\"margin-top:28px;\">"
                + "<a href=\"ghost://login\" id=\"redirectBtn\" style=\"background:linear-gradient(135deg,#8b5cf6,#a855f7);color:#fff;text-decoration:none;padding:14px 28px;border-radius:24px;font-weight:bold;font-size:14px;display:inline-block;\">Open Ghost App &rarr;</a>"
                + "</div>"
                + "<script>"
                + "setTimeout(function() { window.location.href = 'ghost://login'; }, 1200);"
                + "</script>"
                + "</div></body></html>";

        return ResponseEntity.ok(successHtml);
    }

    @GetMapping("/test-email")
    public ResponseEntity<?> testEmail(@RequestParam(defaultValue = "supportghosthub@gmail.com") String to) {
        boolean sent = emailService.dispatchEmail(to, "Test Email from GhostHub", "<h3>Hello from GhostHub!</h3><p>Email delivery test is operational.</p>");
        if (sent) {
            return ResponseEntity.ok("EMAIL_SENT_SUCCESS to " + to);
        } else {
            return ResponseEntity.status(500).body("EMAIL_FAILED: Cloud platform blocked SMTP port 587. Please configure SENDGRID_API_KEY.");
        }
    }
}
