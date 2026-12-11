package com.ghostcommunity.backend.service;

import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    private final JavaMailSender mailSender;

    @Value("${spring.mail.username:supportghosthub@gmail.com}")
    private String fromEmail;

    @Value("${mail.from.name:GhostHub}")
    private String fromName;

    @Value("${sendgrid.api.key:${SENDGRID_API_KEY:}}")
    private String sendGridApiKey;

    /**
     * Send Welcome Greeting Email with full Terms & Conditions upon registration
     * (COMMENTED OUT: No external email dispatch to Gmail)
     */
    public void sendWelcomeRegistrationEmail(String toEmail, String realName) {
        log.info("[In-App Mode] Welcome email to {} skipped (external email dispatch commented out).", toEmail);
        /*
        new Thread(() -> {
            try {
                String greetingName = (realName != null && !realName.isBlank()) ? realName : "Student";
                String subject = "Welcome to Ghost Community 👻 - Campus Anonymous Network";
                ...
                dispatchEmail(toEmail, subject, htmlContent);
            } catch (Exception e) {
                log.error("Failed to send welcome email to {}: {}", toEmail, e.getMessage());
            }
        }).start();
        */
    }

    /**
     * Send Password Reset Email with reset link and 6-digit verification code.
     */
    public void sendPasswordResetEmail(String toEmail, String resetCode) {
        dispatchPasswordResetEmail(toEmail, null, resetCode);
    }

    public void sendPasswordResetEmail(String toEmail, String resetLink, String resetCode) {
        dispatchPasswordResetEmail(toEmail, resetLink, resetCode);
    }

    public boolean dispatchPasswordResetEmail(String toEmail, String resetLink, String resetCode) {
        String subject = "Reset your GhostHub password";
        String htmlContent = buildPasswordResetHtml(resetLink, resetCode);
        return dispatchEmail(toEmail, subject, htmlContent);
    }

    private String buildPasswordResetHtml(String resetLink, String resetCode) {
        String safeCode = escapeHtml(resetCode != null ? resetCode.trim() : "");
        String safeLink = (resetLink != null && !resetLink.isBlank()) ? escapeHtml(resetLink.trim()) : "";
        StringBuilder sb = new StringBuilder();
        sb.append("<div style=\"background-color:#0c0b18;padding:32px 16px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;color:#ffffff;\">")
          .append("<div style=\"max-width:460px;margin:0 auto;background-color:#151426;border:1px solid #26243c;border-radius:18px;padding:28px 24px;\">")
          .append("<h2 style=\"margin:0 0 8px 0;font-size:22px;color:#c084fc;\">GhostHub</h2>")
          .append("<p style=\"margin:0 0 18px 0;color:#cbd5e1;font-size:14px;line-height:1.5;\">")
          .append("Use the 6-digit verification code below in the GhostHub app to reset your password:")
          .append("</p>")
          .append("<div style=\"background-color:#1e1d32;border:1px solid #4c1d95;border-radius:12px;padding:16px;text-align:center;margin-bottom:20px;\">")
          .append("<span style=\"font-size:28px;font-weight:700;letter-spacing:6px;color:#38bdf8;\">")
          .append(safeCode)
          .append("</span>")
          .append("</div>");
        if (!safeLink.isEmpty()) {
            sb.append("<p style=\"margin:0 0 14px 0;color:#cbd5e1;font-size:13px;line-height:1.5;\">")
              .append("Or click the button below to reset it in your browser:")
              .append("</p>")
              .append("<div style=\"text-align:center;margin:18px 0 20px 0;\">")
              .append("<a href=\"").append(safeLink).append("\" style=\"display:inline-block;background-color:#9333ea;color:#ffffff;text-decoration:none;font-weight:700;font-size:14px;padding:12px 26px;border-radius:24px;\">Reset Password</a>")
              .append("</div>");
        }
        sb.append("<p style=\"margin:0;color:#94a3b8;font-size:12px;line-height:1.5;\">")
          .append("This code and link expire in 30 minutes. If you did not request a password reset, you can safely ignore this email.")
          .append("</p>")
          .append("</div></div>");
        return sb.toString();
    }

    /**
     * Dispatches email via SendGrid HTTPS API (Port 443) if configured,
     * or falls back to Spring JavaMailSender (Port 587).
     */
    public boolean dispatchEmail(String toEmail, String subject, String htmlContent) {
        String resolvedFromEmail = (fromEmail != null && !fromEmail.isBlank())
                ? fromEmail.trim()
                : "supportghosthub@gmail.com";
        String resolvedFromName = (fromName != null && !fromName.isBlank())
                ? fromName.trim()
                : "GhostHub";

        // Priority 1: SendGrid HTTPS REST API (Works everywhere, never blocked on Render)
        if (sendGridApiKey != null && !sendGridApiKey.isBlank() && sendGridApiKey.startsWith("SG.")) {
            try {
                boolean sent = sendViaSendGridHttpsApi(resolvedFromEmail, resolvedFromName, toEmail, subject, htmlContent);
                if (sent) {
                    log.info("Email successfully sent via SendGrid HTTPS API to {}", toEmail);
                    return true;
                }
            } catch (Exception e) {
                log.warn("SendGrid HTTPS API failed ({}), falling back to SMTP: {}", e.getMessage(), toEmail);
            }
        }

        // Priority 2: JavaMailSender (SMTP)
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, "utf-8");
            helper.setFrom(resolvedFromEmail, resolvedFromName);
            helper.setTo(toEmail);
            helper.setSubject(subject);
            helper.setText(htmlContent, true);
            mailSender.send(mimeMessage);
            log.info("Email successfully sent via SMTP to: {}", toEmail);
            return true;
        } catch (Exception e) {
            log.error("SMTP sending failed for {}: {}", toEmail, e.getMessage());
            return false;
        }
    }

    /**
     * SendGrid v3 Mail Send API over standard HTTPS (Port 443)
     */
    private boolean sendViaSendGridHttpsApi(
            String resolvedFromEmail,
            String resolvedFromName,
            String toEmail,
            String subject,
            String htmlContent) throws Exception {
        String jsonPayload = "{"
                + "\"personalizations\": [{\"to\": [{\"email\": \"" + escapeJson(toEmail) + "\"}]}],"
                + "\"from\": {\"email\": \"" + escapeJson(resolvedFromEmail) + "\", \"name\": \"" + escapeJson(resolvedFromName) + "\"},"
                + "\"subject\": \"" + escapeJson(subject) + "\","
                + "\"content\": [{\"type\": \"text/html\", \"value\": \"" + escapeJson(htmlContent) + "\"}]"
                + "}";

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://api.sendgrid.com/v3/mail/send"))
                .header("Authorization", "Bearer " + sendGridApiKey.trim())
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 200 && response.statusCode() < 300) {
            return true;
        } else {
            log.error("SendGrid API returned status {}: {}", response.statusCode(), response.body());
            return false;
        }
    }

    private static String escapeJson(String value) {
        if (value == null) return "";
        return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "")
                .replace("\n", "\\n")
                .replace("\t", "\\t");
    }

    private static String escapeHtml(String value) {
        if (value == null) return "";
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
