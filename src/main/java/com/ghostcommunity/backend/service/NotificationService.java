package com.ghostcommunity.backend.service;

import com.ghostcommunity.backend.model.AppNotification;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.repository.AppNotificationRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.AndroidNotification;
import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.Notification;
import com.google.firebase.messaging.SendResponse;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    public static final String ANDROID_CHANNEL_ID = "ghost_default_channel";
    private static final int FCM_BATCH_LIMIT = 500;

    private final AppNotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final SimpMessagingTemplate messagingTemplate;

    @Value("${FIREBASE_SERVICE_ACCOUNT_JSON:}")
    private String firebaseServiceAccountJson;

    private volatile FirebaseApp firebaseApp;

    @PostConstruct
    public void initFirebase() {
        String raw = firebaseServiceAccountJson;
        if (raw == null || raw.isBlank()) {
            raw = System.getenv("FIREBASE_SERVICE_ACCOUNT_JSON");
        }
        if (raw == null || raw.isBlank()) {
            log.warn("[Push] FIREBASE_SERVICE_ACCOUNT_JSON is not set; push delivery runs in DB + WebSocket fallback mode.");
            return;
        }
        try {
            if (!FirebaseApp.getApps().isEmpty()) {
                firebaseApp = FirebaseApp.getInstance();
                return;
            }
            String json = normalizeCredentialsJson(raw);
            try (InputStream stream = new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))) {
                FirebaseOptions options = FirebaseOptions.builder()
                        .setCredentials(GoogleCredentials.fromStream(stream))
                        .build();
                firebaseApp = FirebaseApp.initializeApp(options);
                log.info("[Push] Firebase Admin SDK initialized cleanly.");
            }
        } catch (Exception e) {
            log.error("[Push] Failed to initialize Firebase Admin SDK: {}", e.getMessage());
        }
    }

    private String normalizeCredentialsJson(String raw) {
        String trimmed = raw.trim();
        if (trimmed.startsWith("{")) {
            return trimmed;
        }
        byte[] decoded = Base64.getDecoder().decode(trimmed);
        return new String(decoded, StandardCharsets.UTF_8);
    }

    public boolean isPushEnabled() {
        return firebaseApp != null;
    }

    @Async
    public void notifyPostLike(Long postId, Long postAuthorId, Long likerId, String likerGhostName, String postContent) {
        if (postAuthorId == null || likerId == null || postAuthorId.equals(likerId)) {
            return;
        }
        User author = userRepository.findById(postAuthorId).orElse(null);
        if (author == null) {
            return;
        }
        String actor = (likerGhostName != null && !likerGhostName.isBlank()) ? likerGhostName.trim() : "Someone";
        String title = actor + " liked your post";
        String snippet = cleanPostSnippet(postContent);
        String body = snippet.isEmpty() ? "Tap to view your post" : snippet;

        Map<String, String> data = new HashMap<>();
        data.put("type", "LIKE");
        data.put("targetId", String.valueOf(postId));

        deliverToUsers(List.of(author), "LIKE", title, body, String.valueOf(postId), null, actor, data);
    }

    @Async
    public void notifyRallySectionPoints(Long collegeId, String branchName, int points, int rank, String playerName, int totalBranchPoints) {
        if (collegeId == null || points <= 0 || branchName == null || branchName.isBlank()) {
            return;
        }
        List<User> recipients = userRepository.findAllActiveInCollege(collegeId);
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        String unit = points == 1 ? "point" : "points";
        String title = "\uD83C\uDFC6 " + branchName.trim() + " earned " + points + " " + unit + "!";
        String driver = (playerName != null && !playerName.isBlank()) ? playerName.trim() : "A racer";
        String body = driver + " finished #" + rank + " in Ghost Rally • " + branchName.trim() + ": " + totalBranchPoints + " pts";

        Map<String, String> data = new HashMap<>();
        data.put("type", "RALLY_POINTS");
        data.put("targetId", String.valueOf(collegeId));
        data.put("branch", branchName.trim());
        data.put("points", String.valueOf(points));

        deliverToUsers(recipients, "RALLY_POINTS", title, body, String.valueOf(collegeId), null, branchName.trim(), data);
    }

    @Async
    public void notifyDirectMessage(Long senderId, Long receiverId, String senderDisplayName, String chatMode, String messageContent, String messageType) {
        if (senderId == null || receiverId == null || senderId.equals(receiverId)) {
            return;
        }
        User receiver = userRepository.findById(receiverId).orElse(null);
        if (receiver == null) {
            return;
        }
        boolean isGhost = "GHOST".equalsIgnoreCase(chatMode);
        String cleanMode = isGhost ? "GHOST" : "DIRECT";
        String type = isGhost ? "GHOST_CHAT" : "DM";
        String display = (senderDisplayName != null && !senderDisplayName.isBlank())
                ? senderDisplayName.trim()
                : (isGhost ? "Ghost" : "Student");

        String title = isGhost ? ("\uD83D\uDC7B Ghost message from " + display) : ("\uD83D\uDCAC " + display);
        String body = formatChatPreview(messageContent, messageType);

        Map<String, String> data = new HashMap<>();
        data.put("type", type);
        data.put("targetId", String.valueOf(senderId));
        data.put("chatMode", cleanMode);
        data.put("senderName", display);

        deliverToUsers(List.of(receiver), type, title, body, String.valueOf(senderId), cleanMode, display, data);
    }

    @Async
    public void notifySectionChatMessage(Long sectionId, String sectionName, Long senderId, String senderGhostName, String messageContent, String messageType) {
        if (sectionId == null || senderId == null) {
            return;
        }
        List<User> recipients = userRepository.findActiveSectionRecipients(sectionId, senderId);
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        String sec = (sectionName != null && !sectionName.isBlank()) ? sectionName.trim() : "Section";
        String ghost = (senderGhostName != null && !senderGhostName.isBlank()) ? senderGhostName.trim() : "Ghost";
        String title = "#" + sec + " • " + ghost;
        String body = formatChatPreview(messageContent, messageType);

        Map<String, String> data = new HashMap<>();
        data.put("type", "SECTION_CHAT");
        data.put("targetId", String.valueOf(sectionId));
        data.put("sectionName", sec);
        data.put("senderName", ghost);

        deliverToUsers(recipients, "SECTION_CHAT", title, body, String.valueOf(sectionId), "SECTION", ghost, data);
    }

    @Async
    public void notifyAllCollegeChatMessage(Long collegeId, Long senderId, String senderGhostName, String primarySectionName, String messageContent, String messageType) {
        if (collegeId == null || senderId == null) {
            return;
        }
        List<User> recipients = userRepository.findActiveCollegeRecipients(collegeId, senderId);
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        String ghost = (senderGhostName != null && !senderGhostName.isBlank()) ? senderGhostName.trim() : "Ghost";
        String secTag = (primarySectionName != null && !primarySectionName.isBlank()) ? " (" + primarySectionName.trim() + ")" : "";
        String title = "\uD83D\uDCE2 All College • " + ghost + secTag;
        String body = formatChatPreview(messageContent, messageType);

        Map<String, String> data = new HashMap<>();
        data.put("type", "COLLEGE_CHAT");
        data.put("targetId", String.valueOf(collegeId));
        data.put("senderName", ghost);

        deliverToUsers(recipients, "COLLEGE_CHAT", title, body, String.valueOf(collegeId), "COLLEGE", ghost, data);
    }

    void deliverToUsers(
            List<User> rawRecipients,
            String type,
            String title,
            String body,
            String targetId,
            String chatMode,
            String senderName,
            Map<String, String> data) {

        if (rawRecipients == null || rawRecipients.isEmpty()) {
            return;
        }

        // Deduplicate recipients cleanly while preserving order
        Map<Long, User> uniqueRecipients = new LinkedHashMap<>();
        for (User u : rawRecipients) {
            if (u != null && u.getId() != null) {
                uniqueRecipients.putIfAbsent(u.getId(), u);
            }
        }
        if (uniqueRecipients.isEmpty()) {
            return;
        }

        String safeTitle = truncate(title, 155);
        String safeBody = truncate(body, 490);

        List<AppNotification> entities = new ArrayList<>(uniqueRecipients.size());
        for (User u : uniqueRecipients.values()) {
            entities.add(AppNotification.builder()
                    .recipient(u)
                    .type(type)
                    .title(safeTitle)
                    .body(safeBody)
                    .targetId(targetId)
                    .chatMode(chatMode)
                    .senderName(senderName)
                    .isRead(false)
                    .build());
        }

        List<AppNotification> saved = notificationRepository.saveAll(entities);
        if (saved == null || saved.isEmpty()) {
            saved = entities;
        }

        // Broadcast real-time STOMP notification for connected foreground clients
        for (AppNotification n : saved) {
            if (n.getRecipient() == null || n.getRecipient().getId() == null) {
                continue;
            }
            Map<String, Object> wsPayload = new HashMap<>();
            wsPayload.put("id", n.getId());
            wsPayload.put("type", n.getType());
            wsPayload.put("title", n.getTitle());
            wsPayload.put("body", n.getBody());
            wsPayload.put("targetId", n.getTargetId());
            wsPayload.put("chatMode", n.getChatMode());
            wsPayload.put("senderName", n.getSenderName());
            wsPayload.put("isRead", n.isRead());
            wsPayload.put("createdAt", n.getCreatedAt() != null ? n.getCreatedAt().toString() : LocalDateTime.now().toString());
            try {
                messagingTemplate.convertAndSend("/topic/user/" + n.getRecipient().getId() + "/notifications", (Object) wsPayload);
            } catch (Exception e) {
                log.debug("[Push] STOMP notify failed for user {}: {}", n.getRecipient().getId(), e.getMessage());
            }
        }

        sendFcmMulticast(uniqueRecipients.values(), safeTitle, safeBody, data);
    }

    private void sendFcmMulticast(Collection<User> recipients, String title, String body, Map<String, String> data) {
        if (firebaseApp == null) {
            return;
        }
        Map<String, User> tokenToUser = new LinkedHashMap<>();
        for (User u : recipients) {
            if (u.getFcmToken() != null && !u.getFcmToken().isBlank()) {
                tokenToUser.putIfAbsent(u.getFcmToken().trim(), u);
            }
        }
        if (tokenToUser.isEmpty()) {
            return;
        }

        List<String> allTokens = new ArrayList<>(tokenToUser.keySet());
        FirebaseMessaging messaging = FirebaseMessaging.getInstance(firebaseApp);

        for (int i = 0; i < allTokens.size(); i += FCM_BATCH_LIMIT) {
            List<String> batchTokens = allTokens.subList(i, Math.min(i + FCM_BATCH_LIMIT, allTokens.size()));
            MulticastMessage message = MulticastMessage.builder()
                    .addAllTokens(batchTokens)
                    .setNotification(Notification.builder()
                            .setTitle(title)
                            .setBody(body)
                            .build())
                    .setAndroidConfig(AndroidConfig.builder()
                            .setPriority(AndroidConfig.Priority.HIGH)
                            .setNotification(AndroidNotification.builder()
                                    .setChannelId(ANDROID_CHANNEL_ID)
                                    .setDefaultSound(true)
                                    .build())
                            .build())
                    .putAllData(data != null ? data : Collections.emptyMap())
                    .build();

            try {
                BatchResponse response = messaging.sendEachForMulticast(message);
                if (response.getFailureCount() > 0) {
                    cleanupInvalidTokens(batchTokens, response.getResponses(), tokenToUser);
                }
            } catch (Exception e) {
                log.warn("[Push] FCM multicast error: {}", e.getMessage());
            }
        }
    }

    private void cleanupInvalidTokens(List<String> tokens, List<SendResponse> responses, Map<String, User> tokenToUser) {
        List<User> toUpdate = new ArrayList<>();
        for (int idx = 0; idx < responses.size(); idx++) {
            SendResponse resp = responses.get(idx);
            if (!resp.isSuccessful() && resp.getException() != null) {
                MessagingErrorCode code = resp.getException().getMessagingErrorCode();
                if (code == MessagingErrorCode.UNREGISTERED || code == MessagingErrorCode.INVALID_ARGUMENT) {
                    User u = tokenToUser.get(tokens.get(idx));
                    if (u != null) {
                        u.setFcmToken(null);
                        toUpdate.add(u);
                    }
                }
            }
        }
        if (!toUpdate.isEmpty()) {
            userRepository.saveAll(toUpdate);
        }
    }

    public static String cleanPostSnippet(String content) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String text = content.trim();
        if (text.startsWith("[DIRECT|")) {
            int end = text.indexOf(']');
            if (end != -1) {
                text = text.substring(end + 1).trim();
            }
        } else if (text.startsWith("[DIRECT]")) {
            text = text.substring(8).trim();
        } else if (text.startsWith("[OFFICIAL ADMIN]")) {
            text = text.substring(16).trim();
        }
        return truncate(text.replaceAll("\\s+", " "), 90);
    }

    public static String formatChatPreview(String content, String messageType) {
        String type = messageType != null ? messageType.trim().toUpperCase() : "TEXT";
        if ("IMAGE".equals(type)) return "\uD83D\uDCF7 Sent an image";
        if ("VIDEO".equals(type)) return "\uD83C\uDFA5 Sent a video";
        if ("AUDIO".equals(type) || "VOICE".equals(type)) return "\uD83C\uDFA4 Sent a voice message";
        if ("POST_SHARE".equals(type) || (content != null && content.contains("[POST_SHARE]"))) {
            return "\uD83D\uDD01 Shared a post";
        }
        if ("REVEAL_REQUEST".equals(type)) return "\uD83C\uDFAD Sent an identity reveal request";
        if (content == null || content.isBlank()) return "Sent a new message";
        return truncate(content.replaceAll("\\s+", " ").trim(), 100);
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        if (s.length() <= maxLen) return s;
        return s.substring(0, Math.max(0, maxLen - 3)) + "...";
    }
}
