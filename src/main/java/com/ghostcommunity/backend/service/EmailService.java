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
import java.util.Optional;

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

    @Value("${google.apps.script.url:${GOOGLE_APPS_SCRIPT_URL:}}")
    private String googleAppsScriptUrl;

    @Value("${google.apps.script.secret:${GOOGLE_APPS_SCRIPT_SECRET:}}")
    private String googleAppsScriptSecret;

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
        String plainText = buildPasswordResetPlainText(resetLink, resetCode);
        String htmlContent = buildPasswordResetHtml(resetLink, resetCode);
        return dispatchEmail(toEmail, subject, plainText, htmlContent);
    }

    public boolean dispatchTwoFactorCodeEmail(String toEmail, String code) {
        String safeCode = code != null ? code.trim() : "";
        String subject = "Your GhostHub login verification code";
        String plainText = "GhostHub Login Verification\n\n"
                + "Your 6-digit login code is: " + safeCode + "\n\n"
                + "This code expires in 10 minutes. If you did not try to log in, please change your password right away.";
        String htmlContent = "<div style=\"background-color:#f8fafc;padding:28px 16px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;color:#0f172a;\">"
                + "<div style=\"max-width:460px;margin:0 auto;background-color:#ffffff;border:1px solid #e2e8f0;border-radius:14px;padding:28px 24px;\">"
                + "<h2 style=\"margin:0 0 10px 0;font-size:20px;color:#6d28d9;\">GhostHub</h2>"
                + "<p style=\"margin:0 0 16px 0;color:#334155;font-size:14px;line-height:1.5;\">"
                + "Enter this 6-digit verification code to complete your login:"
                + "</p>"
                + "<div style=\"background-color:#f1f5f9;border:1px solid #cbd5e1;border-radius:10px;padding:14px;text-align:center;margin-bottom:18px;\">"
                + "<span style=\"font-size:26px;font-weight:700;letter-spacing:6px;color:#0f172a;\">"
                + escapeHtml(safeCode)
                + "</span>"
                + "</div>"
                + "<p style=\"margin:0;color:#64748b;font-size:12px;line-height:1.5;\">"
                + "This code expires in 10 minutes. If you did not try to log in, please change your password immediately."
                + "</p>"
                + "</div></div>";
        return dispatchEmail(toEmail, subject, plainText, htmlContent);
    }

    private String buildPasswordResetPlainText(String resetLink, String resetCode) {
        String safeCode = resetCode != null ? resetCode.trim() : "";
        StringBuilder sb = new StringBuilder();
        sb.append("GhostHub Password Reset\n\n")
          .append("Your 6-digit verification code is: ").append(safeCode).append("\n\n");
        if (resetLink != null && !resetLink.isBlank()) {
            sb.append("Or open this link in your browser to reset your password:\n")
              .append(resetLink.trim()).append("\n\n");
        }
        sb.append("This code and link expire in 30 minutes.\n")
          .append("If you did not request a password reset, you can safely ignore this email.");
        return sb.toString();
    }

    private String buildPasswordResetHtml(String resetLink, String resetCode) {
        String safeCode = escapeHtml(resetCode != null ? resetCode.trim() : "");
        String safeLink = (resetLink != null && !resetLink.isBlank()) ? escapeHtml(resetLink.trim()) : "";
        StringBuilder sb = new StringBuilder();
        sb.append("<div style=\"background-color:#f8fafc;padding:28px 16px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Arial,sans-serif;color:#0f172a;\">")
          .append("<div style=\"max-width:460px;margin:0 auto;background-color:#ffffff;border:1px solid #e2e8f0;border-radius:14px;padding:28px 24px;\">")
          .append("<h2 style=\"margin:0 0 10px 0;font-size:20px;color:#6d28d9;\">GhostHub</h2>")
          .append("<p style=\"margin:0 0 16px 0;color:#334155;font-size:14px;line-height:1.5;\">")
          .append("Use the 6-digit verification code below in the GhostHub app to reset your password:")
          .append("</p>")
          .append("<div style=\"background-color:#f1f5f9;border:1px solid #cbd5e1;border-radius:10px;padding:14px;text-align:center;margin-bottom:18px;\">")
          .append("<span style=\"font-size:26px;font-weight:700;letter-spacing:6px;color:#0f172a;\">")
          .append(safeCode)
          .append("</span>")
          .append("</div>");
        if (!safeLink.isEmpty()) {
            sb.append("<p style=\"margin:0 0 12px 0;color:#334155;font-size:13px;line-height:1.5;\">")
              .append("Or reset directly in your browser:")
              .append("</p>")
              .append("<div style=\"text-align:center;margin:16px 0 18px 0;\">")
              .append("<a href=\"").append(safeLink).append("\" style=\"display:inline-block;background-color:#7c3aed;color:#ffffff;text-decoration:none;font-weight:600;font-size:14px;padding:11px 24px;border-radius:8px;\">Reset Password</a>")
              .append("</div>");
        }
        sb.append("<p style=\"margin:0;color:#64748b;font-size:12px;line-height:1.5;\">")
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
        String plainText = htmlToPlainText(htmlContent);
        return dispatchEmail(toEmail, subject, plainText, htmlContent);
    }

    public boolean dispatchEmail(String toEmail, String subject, String plainTextContent, String htmlContent) {
        String cleanToEmail = toEmail != null ? toEmail.trim() : "";
        if (cleanToEmail.isEmpty()) {
            return false;
        }
        String resolvedFromEmail = (fromEmail != null && !fromEmail.isBlank())
                ? fromEmail.trim()
                : "supportghosthub@gmail.com";
        String resolvedFromName = (fromName != null && !fromName.isBlank())
                ? fromName.trim()
                : "GhostHub";
        String resolvedPlainText = (plainTextContent != null && !plainTextContent.isBlank())
                ? plainTextContent
                : htmlToPlainText(htmlContent);
        String resolvedSendGridKey = sendGridApiKey != null ? sendGridApiKey.trim() : "";
        String resolvedAppsScriptUrl = googleAppsScriptUrl != null ? googleAppsScriptUrl.trim() : "";
        String resolvedAppsScriptSecret = googleAppsScriptSecret != null ? googleAppsScriptSecret.trim() : "";

        // Priority 1: Google Apps Script HTTPS Mail Bridge (Official Google servers -> Primary Inbox, bypasses Render SMTP block)
        if (!resolvedAppsScriptUrl.isEmpty() && resolvedAppsScriptUrl.startsWith("https://")) {
            try {
                boolean sent = sendViaGoogleAppsScript(
                        resolvedAppsScriptUrl,
                        resolvedAppsScriptSecret,
                        resolvedFromName,
                        cleanToEmail,
                        subject,
                        resolvedPlainText,
                        htmlContent);
                if (sent) {
                    log.info("Email successfully sent via Google Apps Script (Gmail) to {}", cleanToEmail);
                    return true;
                }
            } catch (Exception e) {
                log.warn("Google Apps Script mail bridge failed ({}), falling back to SendGrid/SMTP: {}",
                        e.getMessage(), cleanToEmail);
            }
        }

        // Priority 2: SendGrid HTTPS REST API (Port 443)
        if (!resolvedSendGridKey.isEmpty() && resolvedSendGridKey.startsWith("SG.")) {
            try {
                boolean sent = sendViaSendGridHttpsApi(
                        resolvedSendGridKey, resolvedFromEmail, resolvedFromName, cleanToEmail, subject, resolvedPlainText, htmlContent);
                if (sent) {
                    log.info("Email successfully sent via SendGrid HTTPS API to {}", cleanToEmail);
                    return true;
                }
            } catch (Exception e) {
                log.warn("SendGrid HTTPS API failed ({}), falling back to SMTP: {}", e.getMessage(), cleanToEmail);
            }
        }

        // Priority 2: JavaMailSender (SMTP)
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "utf-8");
            helper.setFrom(resolvedFromEmail, resolvedFromName);
            helper.setTo(cleanToEmail);
            helper.setSubject(subject);
            helper.setText(resolvedPlainText, htmlContent != null ? htmlContent : resolvedPlainText);
            mailSender.send(mimeMessage);
            log.info("Email successfully sent via SMTP to: {}", cleanToEmail);
            return true;
        } catch (Exception e) {
            log.error("SMTP sending failed for {}: {}", cleanToEmail, e.getMessage());
            return false;
        }
    }

    private boolean sendViaGoogleAppsScript(
            String scriptUrl,
            String secret,
            String fromName,
            String toEmail,
            String subject,
            String plainTextContent,
            String htmlContent) throws Exception {
        String jsonPayload = buildAppsScriptPayload(
                secret, fromName, toEmail, subject, plainTextContent, htmlContent);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(scriptUrl))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        int code = response.statusCode();
        String body = response.body() != null ? response.body() : "";

        if ((code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
            Optional<String> location = response.headers().firstValue("Location");
            if (location.isPresent() && !location.get().isBlank()) {
                HttpRequest followReq = HttpRequest.newBuilder()
                        .uri(URI.create(location.get()))
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
                HttpResponse<String> followResp = client.send(followReq, HttpResponse.BodyHandlers.ofString());
                code = followResp.statusCode();
                body = followResp.body() != null ? followResp.body() : "";
            }
        }

        if (code >= 200 && code < 300) {
            if (body.contains("\"ok\":false") || body.contains("\"ok\": false")) {
                log.error("Google Apps Script rejected email send: {}", body);
                return false;
            }
            return true;
        }
        log.error("Google Apps Script returned status {}: {}", code, body);
        return false;
    }

    public static String buildAppsScriptPayload(
            String secret,
            String fromName,
            String toEmail,
            String subject,
            String plainTextContent,
            String htmlContent) {
        String safePlain = (plainTextContent != null && !plainTextContent.isBlank())
                ? plainTextContent
                : htmlToPlainText(htmlContent);
        String safeHtml = (htmlContent != null && !htmlContent.isBlank()) ? htmlContent : safePlain;
        return "{"
                + "\"secret\": \"" + escapeJson(secret != null ? secret : "") + "\","
                + "\"fromName\": \"" + escapeJson(fromName != null && !fromName.isBlank() ? fromName : "GhostHub") + "\","
                + "\"to\": \"" + escapeJson(toEmail) + "\","
                + "\"subject\": \"" + escapeJson(subject) + "\","
                + "\"text\": \"" + escapeJson(safePlain) + "\","
                + "\"html\": \"" + escapeJson(safeHtml) + "\""
                + "}";
    }

    /**
     * SendGrid v3 Mail Send API over standard HTTPS (Port 443)
     */
    private boolean sendViaSendGridHttpsApi(
            String resolvedSendGridKey,
            String resolvedFromEmail,
            String resolvedFromName,
            String toEmail,
            String subject,
            String plainTextContent,
            String htmlContent) throws Exception {
        String jsonPayload = buildSendGridPayload(
                resolvedFromEmail, resolvedFromName, toEmail, subject, plainTextContent, htmlContent);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("https://api.sendgrid.com/v3/mail/send"))
                .header("Authorization", "Bearer " + resolvedSendGridKey)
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

    public static String buildSendGridPayload(
            String resolvedFromEmail,
            String resolvedFromName,
            String toEmail,
            String subject,
            String plainTextContent,
            String htmlContent) {
        String safePlain = (plainTextContent != null && !plainTextContent.isBlank())
                ? plainTextContent
                : htmlToPlainText(htmlContent);
        String safeHtml = (htmlContent != null && !htmlContent.isBlank()) ? htmlContent : safePlain;
        return "{"
                + "\"personalizations\": [{\"to\": [{\"email\": \"" + escapeJson(toEmail) + "\"}]}],"
                + "\"from\": {\"email\": \"" + escapeJson(resolvedFromEmail) + "\", \"name\": \"" + escapeJson(resolvedFromName) + "\"},"
                + "\"reply_to\": {\"email\": \"" + escapeJson(resolvedFromEmail) + "\", \"name\": \"" + escapeJson(resolvedFromName) + "\"},"
                + "\"subject\": \"" + escapeJson(subject) + "\","
                + "\"tracking_settings\": {\"click_tracking\": {\"enable\": false, \"enable_text\": false}, \"open_tracking\": {\"enable\": false}},"
                + "\"content\": ["
                + "{\"type\": \"text/plain\", \"value\": \"" + escapeJson(safePlain) + "\"},"
                + "{\"type\": \"text/html\", \"value\": \"" + escapeJson(safeHtml) + "\"}"
                + "]"
                + "}";
    }

    private static String htmlToPlainText(String html) {
        if (html == null || html.isBlank()) return "";
        return html
                .replaceAll("<br\\s*/?>", "\n")
                .replaceAll("</(p|div|h\\d|li)>", "\n")
                .replaceAll("<[^>]+>", "")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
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
