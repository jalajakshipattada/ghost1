package com.ghostcommunity.backend.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Public endpoints required by Google Play Store policies and in-app version checks:
 * - GET /api/app/version
 * - GET /privacy-policy
 * - GET /account-deletion
 */
@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
public class AppMetaController {

    @Value("${app.version.latest-code:1}")
    private int latestVersionCode;

    @Value("${app.version.min-code:1}")
    private int minVersionCode;

    @Value("${app.version.store-url:https://play.google.com/store/apps/details?id=com.ghosthub.app}")
    private String storeUrl;

    @Value("${app.version.title:New Update Available}")
    private String updateTitle;

    @Value("${app.version.message:A newer version of GHOST is available on Google Play with improvements and fixes.}")
    private String updateMessage;

    @GetMapping("/api/app/version")
    public ResponseEntity<Map<String, Object>> getAppVersion() {
        int safeLatest = Math.max(1, latestVersionCode);
        int safeMin = Math.max(1, Math.min(minVersionCode, safeLatest));
        String safeUrl = (storeUrl != null && !storeUrl.isBlank())
                ? storeUrl.trim()
                : "https://play.google.com/store/apps/details?id=com.ghosthub.app";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("latestVersionCode", safeLatest);
        body.put("minVersionCode", safeMin);
        body.put("storeUrl", safeUrl);
        body.put("title", updateTitle != null && !updateTitle.isBlank() ? updateTitle : "New Update Available");
        body.put("message", updateMessage != null && !updateMessage.isBlank()
                ? updateMessage
                : "A newer version of GHOST is available on Google Play with improvements and fixes.");
        return ResponseEntity.ok(body);
    }

    @GetMapping(value = "/privacy-policy", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> privacyPolicy() {
        String html = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                  <title>GHOST (GhostHub) — Privacy Policy</title>
                  <style>
                    body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; background: #0b0914; color: #e5e7eb; margin: 0; padding: 32px 18px; line-height: 1.65; }
                    .card { max-width: 780px; margin: 0 auto; background: #141122; border: 1px solid #2a2245; border-radius: 18px; padding: 28px 26px; }
                    h1 { color: #ffffff; margin-top: 0; font-size: 24px; }
                    h2 { color: #c084fc; font-size: 17px; margin-top: 24px; }
                    p, li { color: #d1d5db; font-size: 14.5px; }
                    a { color: #22d3ee; }
                    .muted { color: #9ca3af; font-size: 13px; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>GHOST (GhostHub) Privacy Policy</h1>
                    <p class="muted">Effective Date: December 2026 &bull; Developer Contact: <a href="mailto:supportghosthub@gmail.com">supportghosthub@gmail.com</a></p>
                    <p>GHOST (also published as GhostHub) is a campus social and messaging application that supports anonymous Ghost Mode communities and chats alongside verified Direct connections.</p>

                    <h2>1. Information We Collect</h2>
                    <ul>
                      <li><strong>Account &amp; Profile Details:</strong> Email address, Real Name, chosen anonymous Ghost Name, selected college and section/department, gender badge selection, and optional profile photo.</li>
                      <li><strong>User Content &amp; Media:</strong> Feed posts, comments, likes, poll votes, section/direct messages, stickers, and uploaded photos, videos, or voice notes stored on secure cloud media servers.</li>
                      <li><strong>Notifications &amp; App Diagnostics:</strong> Firebase Cloud Messaging (FCM) device tokens to deliver push notifications and essential diagnostic/security logs.</li>
                    </ul>

                    <h2>2. How Identities Work (Ghost vs Direct)</h2>
                    <ul>
                      <li><strong>Communities &amp; Ghost Chat:</strong> Other students only see your chosen Ghost Name and section; your Real Name and personal profile photo are hidden unless you explicitly post in Direct mode or accept an Identity Reveal Request in Direct chat.</li>
                      <li><strong>Direct Chat &amp; Direct Feed Posts:</strong> Displays your verified Real Name and profile photo to college members.</li>
                    </ul>

                    <h2>3. How We Use Information</h2>
                    <ul>
                      <li>To authenticate accounts, enable real-time chat, feed discovery, and push alerts.</li>
                      <li>To support password resets, optional 2FA verification codes, moderation reports, and user blocking.</li>
                      <li>We do not sell personal user data to third parties or advertisers.</li>
                    </ul>

                    <h2>4. Data Security &amp; Retention</h2>
                    <p>All traffic between the mobile app and our backend uses HTTPS/WSS encryption in transit, and passwords and verification codes are hashed using BCrypt. Content remains stored until deleted by you, your campus administrator (for policy violations), or upon account deletion.</p>

                    <h2>5. Account &amp; Data Deletion</h2>
                    <p>You can permanently delete your account and associated profile, posts, comments, and chats anytime inside the app under <strong>Settings &rarr; Delete Account</strong>, or by visiting our <a href="/account-deletion">Account Deletion Guide</a>.</p>

                    <h2>6. Contact Us</h2>
                    <p>If you have privacy or safety questions, contact <a href="mailto:supportghosthub@gmail.com">supportghosthub@gmail.com</a>.</p>
                  </div>
                </body>
                </html>
                """;
        return ResponseEntity.ok(html);
    }

    @GetMapping(value = "/account-deletion", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> accountDeletion() {
        String html = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                  <title>GHOST (GhostHub) — Account &amp; Data Deletion</title>
                  <style>
                    body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; background: #0b0914; color: #e5e7eb; margin: 0; padding: 32px 18px; line-height: 1.65; }
                    .card { max-width: 720px; margin: 0 auto; background: #141122; border: 1px solid #2a2245; border-radius: 18px; padding: 28px 26px; }
                    h1 { color: #ffffff; margin-top: 0; font-size: 24px; }
                    h2 { color: #22d3ee; font-size: 17px; margin-top: 22px; }
                    p, li { color: #d1d5db; font-size: 14.5px; }
                    a { color: #c084fc; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <h1>Delete Your GHOST Account &amp; Data</h1>
                    <p>You can permanently delete your GHOST (GhostHub) account at any time using either method below:</p>

                    <h2>Option 1: Instant Deletion Inside the App (Recommended)</h2>
                    <ol>
                      <li>Open the <strong>GHOST</strong> app and log in.</li>
                      <li>Go to the <strong>Profile</strong> tab &rarr; tap <strong>Settings</strong>.</li>
                      <li>Tap <strong>Delete Account</strong> and confirm deletion.</li>
                    </ol>
                    <p>Your account, email, real/ghost profile details, posts, comments, likes, poll votes, section messages, direct messages, notifications, and blocks are permanently removed immediately.</p>

                    <h2>Option 2: Request Deletion by Email (If You Uninstalled the App)</h2>
                    <p>Send an email from your registered address to <a href="mailto:supportghosthub@gmail.com?subject=Delete%20My%20GHOST%20Account">supportghosthub@gmail.com</a> with the subject <strong>"Delete My GHOST Account"</strong>. Our support team will verify ownership and permanently remove your account and associated data within 7 business days.</p>

                    <p style="margin-top: 24px;"><a href="/privacy-policy">Read our Privacy Policy</a></p>
                  </div>
                </body>
                </html>
                """;
        return ResponseEntity.ok(html);
    }
}
