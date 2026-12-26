package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.AppNotification;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.repository.AppNotificationRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final UserRepository userRepository;
    private final AppNotificationRepository notificationRepository;

    private User getCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) auth.getPrincipal();
        return userRepository.findById(userDetails.getId()).orElseThrow();
    }

    @PostMapping("/token")
    public ResponseEntity<?> registerFcmToken(@RequestBody Map<String, String> body) {
        User user = getCurrentUser();
        String token = body != null ? body.get("token") : null;
        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "FCM token is required"));
        }
        String cleanToken = token.trim();
        userRepository.clearTokenFromOtherUsers(cleanToken, user.getId());
        user.setFcmToken(cleanToken);
        userRepository.save(user);
        return ResponseEntity.ok(Map.of("status", "registered"));
    }

    @DeleteMapping("/token")
    public ResponseEntity<?> clearFcmToken() {
        User user = getCurrentUser();
        user.setFcmToken(null);
        userRepository.save(user);
        return ResponseEntity.ok(Map.of("status", "cleared"));
    }

    @GetMapping
    public ResponseEntity<?> getMyNotifications(@RequestParam(defaultValue = "50") int limit) {
        User user = getCurrentUser();
        int safeLimit = Math.max(1, Math.min(limit, 100));
        int fetchWindow = Math.min(Math.max(safeLimit * 4, 200), 500);
        List<AppNotification> rawItems = notificationRepository
                .findByRecipientIdOrderByCreatedAtDesc(user.getId(), PageRequest.of(0, fetchWindow));
        List<AppNotification> activityItems = (rawItems == null ? List.<AppNotification>of() : rawItems)
                .stream()
                .filter(n -> !NotificationService.isPlainChatMessageNotification(n, user))
                .toList();
        boolean hadFilteredChatSpam = rawItems != null && activityItems.size() < rawItems.size();
        long unreadCount = hadFilteredChatSpam
                ? activityItems.stream().filter(n -> !n.isRead()).count()
                : notificationRepository.countByRecipientIdAndIsReadFalse(user.getId());

        List<Map<String, Object>> payload = activityItems.stream()
                .limit(safeLimit)
                .map(n -> {
                    Map<String, Object> row = new HashMap<>();
                    row.put("id", n.getId());
                    row.put("type", n.getType());
                    row.put("title", n.getTitle());
                    row.put("body", n.getBody());
                    row.put("targetId", n.getTargetId());
                    row.put("chatMode", n.getChatMode());
                    row.put("senderName", n.getSenderName());
                    row.put("isRead", n.isRead());
                    row.put("createdAt", n.getCreatedAt());
                    return row;
                }).toList();

        return ResponseEntity.ok(Map.of(
                "unreadCount", unreadCount,
                "notifications", payload
        ));
    }

    @GetMapping("/unread-count")
    public ResponseEntity<?> getUnreadCount() {
        User user = getCurrentUser();
        return ResponseEntity.ok(Map.of("unreadCount", resolveBellUnreadCount(user)));
    }

    @PostMapping("/read-all")
    public ResponseEntity<?> markAllRead() {
        User user = getCurrentUser();
        notificationRepository.markAllAsRead(user.getId());
        return ResponseEntity.ok(Map.of("status", "ok", "unreadCount", 0));
    }

    @PostMapping("/{notificationId}/read")
    public ResponseEntity<?> markOneRead(@PathVariable Long notificationId) {
        User user = getCurrentUser();
        notificationRepository.markOneAsRead(notificationId, user.getId());
        return ResponseEntity.ok(Map.of("status", "ok", "unreadCount", resolveBellUnreadCount(user)));
    }

    private long resolveBellUnreadCount(User user) {
        List<AppNotification> recent = notificationRepository
                .findByRecipientIdOrderByCreatedAtDesc(user.getId(), PageRequest.of(0, 200));
        if (recent != null && !recent.isEmpty()) {
            long nonChatTotal = recent.stream()
                    .filter(n -> !NotificationService.isPlainChatMessageNotification(n, user))
                    .count();
            if (nonChatTotal < recent.size()) {
                return recent.stream()
                        .filter(n -> !NotificationService.isPlainChatMessageNotification(n, user))
                        .filter(n -> !n.isRead())
                        .count();
            }
        }
        return notificationRepository.countByRecipientIdAndIsReadFalse(user.getId());
    }

    @GetMapping("/preferences")
    public ResponseEntity<?> getPreferences() {
        User user = getCurrentUser();
        return ResponseEntity.ok(Map.of(
                "sectionNotifications", user.isNotifySectionMessages(),
                "dmNotifications", user.isNotifyDirectMessages(),
                "mentionNotifications", user.isNotifyMentionsAndReveals(),
                "soundEnabled", user.isNotifySoundEnabled()
        ));
    }

    @PutMapping("/preferences")
    public ResponseEntity<?> updatePreferences(@RequestBody Map<String, Object> body) {
        User user = getCurrentUser();
        if (body != null) {
            if (body.get("sectionNotifications") instanceof Boolean b) {
                user.setNotifySectionMessages(b);
            }
            if (body.get("dmNotifications") instanceof Boolean b) {
                user.setNotifyDirectMessages(b);
            }
            if (body.get("mentionNotifications") instanceof Boolean b) {
                user.setNotifyMentionsAndReveals(b);
            }
            if (body.get("soundEnabled") instanceof Boolean b) {
                user.setNotifySoundEnabled(b);
            }
            userRepository.save(user);
        }
        return ResponseEntity.ok(Map.of(
                "sectionNotifications", user.isNotifySectionMessages(),
                "dmNotifications", user.isNotifyDirectMessages(),
                "mentionNotifications", user.isNotifyMentionsAndReveals(),
                "soundEnabled", user.isNotifySoundEnabled()
        ));
    }
}
