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
    public static final String ANDROID_SILENT_CHANNEL_ID = "ghost_silent_channel";
    private static final int FCM_BATCH_LIMIT = 500;

    private final AppNotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final SimpMessagingTemplate messagingTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.repository.PostRepository postRepository;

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
    public void notifyPostLike(Long postId, Long postAuthorId, Long likerId, String postContent) {
        notifyPostLike(postId, postAuthorId, likerId, postContent, null, false, false);
    }

    @Async
    public void notifyPostLike(
            Long postId,
            Long postAuthorId,
            Long likerId,
            String postContent,
            String mediaType,
            boolean hasVideo,
            boolean hasImage) {
        if (postAuthorId == null || likerId == null || postAuthorId.equals(likerId)) {
            return;
        }
        User author = userRepository.findById(postAuthorId).orElse(null);
        if (author == null) {
            return;
        }
        User liker = userRepository.findByIdWithSectionAndCollege(likerId)
                .orElseGet(() -> userRepository.findById(likerId).orElse(null));
        String actorTag = formatRealActorTag(liker);
        String mediaNoun = resolvePostMediaNoun(postContent, mediaType, hasVideo, hasImage);
        String title = actorTag + " liked your " + mediaNoun;
        String snippet = cleanPostSnippet(postContent);
        String body = snippet.isEmpty() ? ("Tap to view your " + mediaNoun) : snippet;

        Map<String, String> data = new HashMap<>();
        data.put("type", "LIKE");
        data.put("targetId", String.valueOf(postId));

        deliverToUsers(List.of(author), "LIKE", title, body, String.valueOf(postId), null, actorTag, data);
    }

    @Async
    public void notifyPostComment(Long postId, Long postAuthorId, Long commenterId, String commentContent, String postContent) {
        notifyPostComment(postId, postAuthorId, commenterId, commentContent, postContent, null, false, false);
    }

    @Async
    public void notifyPostComment(
            Long postId,
            Long postAuthorId,
            Long commenterId,
            String commentContent,
            String postContent,
            String mediaType,
            boolean hasVideo,
            boolean hasImage) {
        if (postAuthorId == null || commenterId == null || postAuthorId.equals(commenterId)) {
            return;
        }
        User author = userRepository.findById(postAuthorId).orElse(null);
        if (author == null) {
            return;
        }
        User commenter = userRepository.findByIdWithSectionAndCollege(commenterId)
                .orElseGet(() -> userRepository.findById(commenterId).orElse(null));
        String actorTag = formatRealActorTag(commenter);
        String mediaNoun = resolvePostMediaNoun(postContent, mediaType, hasVideo, hasImage);
        String title = "\uD83D\uDCAC " + actorTag + " commented on your " + mediaNoun;
        String commentPreview = cleanCommentSnippet(commentContent);
        String fallback = cleanPostSnippet(postContent);
        String body = !commentPreview.isEmpty() ? commentPreview : (fallback.isEmpty() ? "Tap to view comment" : fallback);

        Map<String, String> data = new HashMap<>();
        data.put("type", "COMMENT");
        data.put("targetId", String.valueOf(postId));

        deliverToUsers(List.of(author), "COMMENT", title, body, String.valueOf(postId), null, actorTag, data);
    }

    @Async
    public void notifyCommentReply(
            Long postId,
            Long recipientCommentAuthorId,
            Long replierId,
            String replyContent,
            String parentCommentContent) {
        if (recipientCommentAuthorId == null || replierId == null
                || recipientCommentAuthorId.equals(replierId)) {
            return;
        }
        User recipient = userRepository.findById(recipientCommentAuthorId).orElse(null);
        if (recipient == null) {
            return;
        }
        User replier = userRepository.findByIdWithSectionAndCollege(replierId)
                .orElseGet(() -> userRepository.findById(replierId).orElse(null));
        String actorTag = formatRealActorTag(replier);
        String title = "\uD83D\uDCAC " + actorTag + " replied to your comment";
        String replyPreview = cleanCommentSnippet(replyContent);
        String parentPreview = cleanCommentSnippet(parentCommentContent);
        String body = !replyPreview.isEmpty()
                ? replyPreview
                : (parentPreview.isEmpty() ? "Tap to view reply" : parentPreview);

        Map<String, String> data = new HashMap<>();
        data.put("type", "COMMENT");
        data.put("targetId", String.valueOf(postId));

        deliverToUsers(List.of(recipient), "COMMENT", title, body, String.valueOf(postId), null, actorTag, data);
    }

    @Async
    public void notifyCommentLike(
            Long postId,
            Long commentId,
            Long commentAuthorId,
            Long likerId,
            String commentContent) {
        if (commentAuthorId == null || likerId == null
                || commentAuthorId.equals(likerId)) {
            return;
        }
        User recipient = userRepository.findById(commentAuthorId).orElse(null);
        if (recipient == null) {
            return;
        }
        User liker = userRepository.findByIdWithSectionAndCollege(likerId)
                .orElseGet(() -> userRepository.findById(likerId).orElse(null));

        boolean useGhostIdentity = false;
        if (postRepository != null && postId != null) {
            var post = postRepository.findById(postId).orElse(null);
            if (post != null) {
                boolean isPostDirect = post.getContent() != null && post.getContent().startsWith("[DIRECT");
                boolean isOfficialBroadcast = Boolean.TRUE.equals(post.getIsPinned())
                        || "AD".equalsIgnoreCase(post.getMediaType())
                        || (post.getContent() != null && post.getContent().startsWith("[OFFICIAL ADMIN]"));
                useGhostIdentity = !isPostDirect
                        && !isOfficialBroadcast
                        && post.getAuthor() != null
                        && post.getAuthor().getId() != null
                        && post.getAuthor().getId().equals(likerId);
            }
        }

        String actorTag = useGhostIdentity ? formatGhostActorTag(liker) : formatRealActorTag(liker);
        String title = actorTag + " liked your comment";
        String commentPreview = cleanCommentSnippet(commentContent);
        String body = commentPreview.isEmpty() ? "Tap to view comment" : commentPreview;

        Map<String, String> data = new HashMap<>();
        data.put("type", "LIKE");
        data.put("targetId", String.valueOf(postId));
        if (commentId != null) {
            data.put("commentId", String.valueOf(commentId));
        }

        deliverToUsers(List.of(recipient), "LIKE", title, body, String.valueOf(postId), null, actorTag, data);
    }

    public static String formatGhostActorTag(User user) {
        String ghost = (user != null && user.getGhostName() != null && !user.getGhostName().isBlank())
                ? user.getGhostName().trim()
                : "Ghost";
        return "\uD83D\uDC7B " + ghost;
    }

    @Async
    public void notifyRallySectionPoints(
            Long collegeId,
            String earnedBranch,
            int points,
            int rank,
            String playerName,
            int earnedBranchTotal,
            String topBranchName,
            int topBranchPoints,
            boolean topChanged) {
        if (collegeId == null || points <= 0 || earnedBranch == null || earnedBranch.isBlank()) {
            return;
        }
        List<User> recipients = userRepository.findAllActiveInCollege(collegeId);
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        String cleanEarned = earnedBranch.trim();
        String leader = (topBranchName != null && !topBranchName.isBlank()) ? topBranchName.trim() : cleanEarned;
        int leaderPts = topBranchPoints > 0 ? topBranchPoints : earnedBranchTotal;
        String unit = points == 1 ? "point" : "points";
        String driver = (playerName != null && !playerName.isBlank()) ? playerName.trim() : "A racer";

        String title;
        String body;
        if (leader.equalsIgnoreCase(cleanEarned) || topChanged) {
            title = "\uD83C\uDFC6 " + leader + " is at the top (+" + points + " " + unit + ")!";
            body = driver + " finished #" + rank + " for " + cleanEarned + " (" + leaderPts + " pts total) — Play for your branch to increase points!";
        } else {
            title = "\uD83D\uDD25 " + cleanEarned + " gained +" + points + " " + unit + " • " + leader + " leads #1!";
            body = driver + " finished #" + rank + " (" + cleanEarned + ": " + earnedBranchTotal + " pts). " + leader + " leads with " + leaderPts + " pts — Play for your branch!";
        }

        Map<String, String> data = new HashMap<>();
        data.put("type", "RALLY_POINTS");
        data.put("targetId", String.valueOf(collegeId));
        data.put("branch", cleanEarned);
        data.put("topBranch", leader);
        data.put("points", String.valueOf(points));

        deliverToUsers(recipients, "RALLY_POINTS", title, body, String.valueOf(collegeId), null, leader, data);
    }

    @Async
    public void notifyRallySoloStarted(
            Long collegeId,
            Long actorUserId,
            String playerName,
            String branchName) {
        if (collegeId == null || actorUserId == null) {
            return;
        }
        List<User> recipients = userRepository.findActiveCollegeRecipients(collegeId, actorUserId);
        if (recipients == null || recipients.isEmpty()) {
            log.info("[Push] Solo notify skipped: no active other users in college {}", collegeId);
            return;
        }
        String driver = (playerName != null && !playerName.isBlank()) ? playerName.trim() : "A classmate";
        String cleanBranch = (branchName != null && !branchName.isBlank()) ? branchName.trim() : "";
        String fromPart = !cleanBranch.isEmpty() ? (driver + " from " + cleanBranch) : driver;

        String title = "\uD83C\uDFCE\uFE0F " + fromPart + " is playing Solo in Rally 3D!";
        String body = fromPart + " is racing right now — catch up with them & play Rally 3D!";

        Map<String, String> data = new HashMap<>();
        data.put("type", "RALLY_SOLO");
        data.put("targetId", String.valueOf(collegeId));
        data.put("branch", cleanBranch);
        data.put("playerName", driver);

        log.info("[Push] Sending RALLY_SOLO notification for {} to {} college users (collegeId={})",
                fromPart, recipients.size(), collegeId);
        deliverToUsers(recipients, "RALLY_SOLO", title, body, String.valueOf(collegeId), null, driver, data);
    }

    @Async
    public void notifyDirectMessage(Long senderId, Long receiverId, String senderDisplayName, String chatMode, String messageContent, String messageType) {
        sendDirectMessageNotification(senderId, receiverId, senderDisplayName, chatMode, messageContent, messageType, null, false);
    }

    @Async
    public void notifyDirectMessage(Long senderId, Long receiverId, String senderDisplayName, String chatMode, String messageContent, String messageType, String threadKey, boolean partnerRealKnown) {
        sendDirectMessageNotification(senderId, receiverId, senderDisplayName, chatMode, messageContent, messageType, threadKey, partnerRealKnown);
    }

    private void sendDirectMessageNotification(Long senderId, Long receiverId, String senderDisplayName, String chatMode, String messageContent, String messageType, String threadKey, boolean partnerRealKnown) {
        if (senderId == null || receiverId == null || senderId.equals(receiverId)) {
            return;
        }
        User receiver = userRepository.findById(receiverId).orElse(null);
        if (receiver == null) {
            return;
        }
        boolean isGhost = "GHOST".equalsIgnoreCase(chatMode);
        String cleanMode = isGhost ? "GHOST" : "DIRECT";
        boolean isRevealReq = "REVEAL_REQUEST".equalsIgnoreCase(messageType);
        String type = isRevealReq ? "REVEAL_REQUEST" : (isGhost ? "GHOST_CHAT" : "DM");
        String display = (senderDisplayName != null && !senderDisplayName.isBlank())
                ? senderDisplayName.trim()
                : (isGhost ? "Ghost" : "Student");

        String title;
        String body;
        if (isRevealReq) {
            title = "\uD83C\uDFAD " + display + " requested to reveal identity!";
            body = "Open Ghost Chat to accept or decline this reveal request.";
        } else {
            title = isGhost ? ("\uD83D\uDC7B Ghost message from " + display) : ("\uD83D\uDCAC " + display);
            body = formatChatPreview(messageContent, messageType);
        }

        Map<String, String> data = new HashMap<>();
        data.put("type", type);
        data.put("targetId", String.valueOf(senderId));
        data.put("chatMode", cleanMode);
        data.put("senderName", display);
        if (threadKey != null && !threadKey.isBlank()) {
            data.put("threadKey", threadKey.trim().toUpperCase());
        }
        data.put("partnerRealKnown", String.valueOf(!isGhost || partnerRealKnown));

        if (isRevealReq) {
            deliverToUsers(List.of(receiver), type, title, body, String.valueOf(senderId), cleanMode, display, data);
        } else {
            deliverPushOnly(List.of(receiver), type, title, body, String.valueOf(senderId), data);
        }
    }

    @Async
    public void notifyIdentityRevealed(Long acceptorId, Long partnerId, String acceptorRealName) {
        if (acceptorId == null || partnerId == null || acceptorId.equals(partnerId)) {
            return;
        }
        User partner = userRepository.findById(partnerId).orElse(null);
        if (partner == null) {
            return;
        }
        String display = (acceptorRealName != null && !acceptorRealName.isBlank()) ? acceptorRealName.trim() : "Your Ghost partner";
        String title = "\uD83C\uDFAD Identities Revealed with " + display + "!";
        String body = display + " accepted your identity reveal request. Tap to view Direct Chat.";

        Map<String, String> data = new HashMap<>();
        data.put("type", "DM");
        data.put("targetId", String.valueOf(acceptorId));
        data.put("chatMode", "DIRECT");
        data.put("senderName", display);

        deliverToUsers(List.of(partner), "DM", title, body, String.valueOf(acceptorId), "DIRECT", display, data);
    }

    @Async
    public void notifyIdentityRevealDeclined(Long declinerId, Long partnerId, String declinerGhostName) {
        sendIdentityRevealDeclinedNotification(declinerId, partnerId, declinerGhostName, null, false);
    }

    @Async
    public void notifyIdentityRevealDeclined(Long declinerId, Long partnerId, String declinerGhostName, String threadKey, boolean partnerRealKnown) {
        sendIdentityRevealDeclinedNotification(declinerId, partnerId, declinerGhostName, threadKey, partnerRealKnown);
    }

    private void sendIdentityRevealDeclinedNotification(Long declinerId, Long partnerId, String declinerGhostName, String threadKey, boolean partnerRealKnown) {
        if (declinerId == null || partnerId == null || declinerId.equals(partnerId)) {
            return;
        }
        User partner = userRepository.findById(partnerId).orElse(null);
        if (partner == null) {
            return;
        }
        String ghost = (declinerGhostName != null && !declinerGhostName.isBlank())
                ? declinerGhostName.trim()
                : "Ghost";
        String title = "\uD83D\uDC7B " + ghost + " declined your reveal request";
        String body = ghost + " chose to stay anonymous in Ghost Chat.";

        Map<String, String> data = new HashMap<>();
        data.put("type", "GHOST_CHAT");
        data.put("targetId", String.valueOf(declinerId));
        data.put("chatMode", "GHOST");
        data.put("senderName", ghost);
        if (threadKey != null && !threadKey.isBlank()) {
            data.put("threadKey", threadKey.trim().toUpperCase());
        }
        data.put("partnerRealKnown", String.valueOf(partnerRealKnown));

        deliverToUsers(List.of(partner), "GHOST_CHAT", title, body, String.valueOf(declinerId), "GHOST", ghost, data);
    }

    @Async
    public void notifySectionChatMessage(Long collegeId, Long sectionId, String sectionName, Long senderId, String senderGhostName, String messageContent, String messageType) {
        if (sectionId == null || senderId == null) {
            return;
        }
        // Notify all other active students across the college dynamically (supports Admin-added sections)
        List<User> recipients = collegeId != null
                ? userRepository.findActiveCollegeRecipients(collegeId, senderId)
                : userRepository.findActiveSectionRecipients(sectionId, senderId);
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

        deliverCommunityChatMessage(recipients, "SECTION_CHAT", title, body, String.valueOf(sectionId), "SECTION", ghost, data);
    }

    /**
     * Notifies all active members in the college/community when a Ghost starts a new Weird Story.
     * Strictly uses Ghost Name only (never exposes real names). Subsequent continuations do NOT notify.
     */
    @Async
    public void notifySectionWeirdStoryStarted(
            Long collegeId,
            Long sectionId,
            String sectionName,
            Long starterId,
            String starterGhostName,
            String storyTitle,
            String openingSnippet) {
        if (sectionId == null || starterId == null) {
            return;
        }
        List<User> recipients = collegeId != null
                ? userRepository.findActiveCollegeRecipients(collegeId, starterId)
                : userRepository.findActiveSectionRecipients(sectionId, starterId);
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        String sec = (sectionName != null && !sectionName.isBlank()) ? sectionName.trim() : "Section";
        String ghost = (starterGhostName != null && !starterGhostName.isBlank()) ? starterGhostName.trim() : "Ghost";
        String cleanTitle = (storyTitle != null && !storyTitle.isBlank()) ? storyTitle.trim() : "Weird Story";
        String title = "\uD83D\uDCD6 #" + sec + " • " + ghost + " started a Weird Story";
        String snippet = truncate((openingSnippet != null ? openingSnippet.replaceAll("\\s+", " ").trim() : ""), 90);
        String body = snippet.isEmpty()
                ? ("\"" + cleanTitle + "\" • Add 8 words to continue!")
                : (cleanTitle + ": " + snippet);

        Map<String, String> data = new HashMap<>();
        data.put("type", "SECTION_CHAT");
        data.put("targetId", String.valueOf(sectionId));
        data.put("sectionName", sec);
        data.put("senderName", ghost);
        data.put("storyEvent", "STARTED");

        deliverCommunityChatMessage(recipients, "SECTION_CHAT", title, body, String.valueOf(sectionId), "SECTION", ghost, data);
    }

    /**
     * Notifies all active members in the college/community when a Time Capsule is dropped or unlocked.
     * Enforces Ghost-only identity (never leaks real names).
     */
    @Async
    public void notifySectionCapsuleEvent(
            Long collegeId,
            Long sectionId,
            String sectionName,
            Long senderId,
            String senderGhostName,
            String capsuleMediaType,
            String capsuleTitle,
            java.time.Instant unlockAt,
            boolean unlocked) {
        if (sectionId == null || senderId == null) {
            return;
        }
        List<User> recipients = collegeId != null
                ? userRepository.findActiveCollegeRecipients(collegeId, senderId)
                : userRepository.findActiveSectionRecipients(sectionId, senderId);
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        String sec = (sectionName != null && !sectionName.isBlank()) ? sectionName.trim() : "Section";
        String ghost = (senderGhostName != null && !senderGhostName.isBlank()) ? senderGhostName.trim() : "Ghost";
        String cleanHint = TimeCapsuleHelper.sanitizeTitle(capsuleTitle);
        String noun = TimeCapsuleHelper.formatMediaNoun(capsuleMediaType);
        String title = unlocked
                ? ("\uD83D\uDD13 #" + sec + " • " + ghost + "'s Time Capsule unlocked!")
                : ("\u23F3 #" + sec + " • " + ghost + " dropped a Time Capsule");
        String body = unlocked
                ? (cleanHint != null ? (noun + " • \"" + cleanHint + "\" is now open!") : (noun + " is now open! Tap to view."))
                : TimeCapsuleHelper.formatCapsuleHintSnippet(capsuleMediaType, capsuleTitle, unlockAt);

        Map<String, String> data = new HashMap<>();
        data.put("type", "SECTION_CHAT");
        data.put("targetId", String.valueOf(sectionId));
        data.put("sectionName", sec);
        data.put("senderName", ghost);
        data.put("capsuleEvent", unlocked ? "UNLOCKED" : "DROPPED");

        deliverCommunityChatMessage(recipients, "SECTION_CHAT", title, body, String.valueOf(sectionId), "SECTION", ghost, data);
    }

    /**
     * Notifies the Direct or Ghost DM partner when a Time Capsule is dropped or unlocked.
     * In GHOST mode, senderDisplayName must strictly be the Ghost Name.
     */
    @Async
    public void notifyDirectCapsuleEvent(
            Long senderId,
            Long receiverId,
            String senderDisplayName,
            String chatMode,
            String capsuleMediaType,
            String capsuleTitle,
            java.time.Instant unlockAt,
            boolean unlocked) {
        sendDirectCapsuleEventNotification(senderId, receiverId, senderDisplayName, chatMode, capsuleMediaType, capsuleTitle, unlockAt, unlocked, null, false);
    }

    @Async
    public void notifyDirectCapsuleEvent(
            Long senderId,
            Long receiverId,
            String senderDisplayName,
            String chatMode,
            String capsuleMediaType,
            String capsuleTitle,
            java.time.Instant unlockAt,
            boolean unlocked,
            String threadKey,
            boolean partnerRealKnown) {
        sendDirectCapsuleEventNotification(senderId, receiverId, senderDisplayName, chatMode, capsuleMediaType, capsuleTitle, unlockAt, unlocked, threadKey, partnerRealKnown);
    }

    private void sendDirectCapsuleEventNotification(
            Long senderId,
            Long receiverId,
            String senderDisplayName,
            String chatMode,
            String capsuleMediaType,
            String capsuleTitle,
            java.time.Instant unlockAt,
            boolean unlocked,
            String threadKey,
            boolean partnerRealKnown) {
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
        String noun = TimeCapsuleHelper.formatMediaNoun(capsuleMediaType);
        String cleanHint = TimeCapsuleHelper.sanitizeTitle(capsuleTitle);

        String title;
        if (unlocked) {
            title = isGhost
                    ? ("\uD83D\uDD13 Ghost Time Capsule from " + display + " unlocked!")
                    : ("\uD83D\uDD13 Time Capsule from " + display + " is now open!");
        } else {
            title = isGhost
                    ? ("\u23F3 " + display + " sent you a Ghost Time Capsule")
                    : ("\u23F3 " + display + " sent you a Time Capsule");
        }
        String body = unlocked
                ? (cleanHint != null ? (noun + " • \"" + cleanHint + "\" is now open!") : (noun + " is now open! Tap to view."))
                : TimeCapsuleHelper.formatCapsuleHintSnippet(capsuleMediaType, capsuleTitle, unlockAt);

        Map<String, String> data = new HashMap<>();
        data.put("type", type);
        data.put("targetId", String.valueOf(senderId));
        data.put("chatMode", cleanMode);
        data.put("senderName", display);
        data.put("capsuleEvent", unlocked ? "UNLOCKED" : "DROPPED");
        if (threadKey != null && !threadKey.isBlank()) {
            data.put("threadKey", threadKey.trim().toUpperCase());
        }
        data.put("partnerRealKnown", String.valueOf(!isGhost || partnerRealKnown));

        deliverToUsers(List.of(receiver), type, title, body, String.valueOf(senderId), cleanMode, display, data);
    }

    @Async
    public void notifyMessageReaction(
            String chatContext,
            Long messageAuthorId,
            Long reactorId,
            String reactorDisplayName,
            String emoji,
            String messageContent,
            String messageType,
            Long targetId,
            String sectionName) {
        sendMessageReactionNotification(chatContext, messageAuthorId, reactorId, reactorDisplayName, emoji, messageContent, messageType, targetId, sectionName, null, false);
    }

    @Async
    public void notifyMessageReaction(
            String chatContext,
            Long messageAuthorId,
            Long reactorId,
            String reactorDisplayName,
            String emoji,
            String messageContent,
            String messageType,
            Long targetId,
            String sectionName,
            String threadKey,
            boolean partnerRealKnown) {
        sendMessageReactionNotification(chatContext, messageAuthorId, reactorId, reactorDisplayName, emoji, messageContent, messageType, targetId, sectionName, threadKey, partnerRealKnown);
    }

    private void sendMessageReactionNotification(
            String chatContext,
            Long messageAuthorId,
            Long reactorId,
            String reactorDisplayName,
            String emoji,
            String messageContent,
            String messageType,
            Long targetId,
            String sectionName,
            String threadKey,
            boolean partnerRealKnown) {
        if (messageAuthorId == null || reactorId == null || messageAuthorId.equals(reactorId) || emoji == null || emoji.isBlank()) {
            return;
        }
        User author = userRepository.findById(messageAuthorId).orElse(null);
        if (author == null) {
            return;
        }

        String ctx = chatContext != null ? chatContext.trim().toUpperCase() : "COMMUNITY";
        boolean isGhost = "GHOST".equals(ctx);
        boolean isDirect = "DIRECT".equals(ctx);
        String display = (reactorDisplayName != null && !reactorDisplayName.isBlank())
                ? reactorDisplayName.trim()
                : (isDirect ? "Student" : "Ghost");
        String mediaLabel = describeMessageTarget(messageContent, messageType);

        String type;
        String chatMode;
        String title;
        String routeTargetId;
        if (isDirect) {
            type = "DM";
            chatMode = "DIRECT";
            routeTargetId = String.valueOf(reactorId);
            title = "\uD83D\uDCAC " + display + " reacted " + emoji + " to " + mediaLabel;
        } else if (isGhost) {
            type = "GHOST_CHAT";
            chatMode = "GHOST";
            routeTargetId = String.valueOf(reactorId);
            title = "\uD83D\uDC7B " + display + " reacted " + emoji + " to " + mediaLabel;
        } else {
            type = (sectionName != null && !sectionName.isBlank() && targetId != null) ? "SECTION_CHAT" : "COLLEGE_CHAT";
            chatMode = (sectionName != null && !sectionName.isBlank()) ? "SECTION" : "COLLEGE";
            routeTargetId = targetId != null ? String.valueOf(targetId) : "0";
            String prefix = (sectionName != null && !sectionName.isBlank()) ? ("#" + sectionName.trim() + " • ") : "\uD83D\uDCE2 All College • ";
            title = prefix + display + " reacted " + emoji + " to " + mediaLabel;
        }

        String preview = formatReactionPreview(messageContent, messageType);
        Map<String, String> data = new HashMap<>();
        data.put("type", type);
        data.put("targetId", routeTargetId);
        data.put("chatMode", chatMode);
        data.put("senderName", display);
        if (threadKey != null && !threadKey.isBlank()) {
            data.put("threadKey", threadKey.trim().toUpperCase());
        }
        if (isGhost || isDirect) {
            data.put("partnerRealKnown", String.valueOf(!isGhost || partnerRealKnown));
        }
        if (sectionName != null && !sectionName.isBlank()) {
            data.put("sectionName", sectionName.trim());
        }

        deliverToUsers(List.of(author), type, title, preview, routeTargetId, chatMode, display, data);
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

        deliverCommunityChatMessage(recipients, "COLLEGE_CHAT", title, body, String.valueOf(collegeId), "COLLEGE", ghost, data);
    }

    @Async
    public void notifyPollVote(
            Long pollAuthorId,
            Long voterId,
            String voterGhostName,
            String pollQuestion,
            String optionText,
            Long sectionId,
            String sectionName,
            Long collegeId) {
        if (pollAuthorId == null || voterId == null || pollAuthorId.equals(voterId)) {
            return;
        }
        User author = userRepository.findById(pollAuthorId).orElse(null);
        if (author == null) {
            return;
        }
        String ghost = (voterGhostName != null && !voterGhostName.isBlank()) ? voterGhostName.trim() : "Ghost";
        String type = sectionId != null ? "SECTION_CHAT" : "COLLEGE_CHAT";
        String chatMode = sectionId != null ? "SECTION" : "COLLEGE";
        String routeTargetId = sectionId != null
                ? String.valueOf(sectionId)
                : (collegeId != null ? String.valueOf(collegeId) : "0");
        String prefix = (sectionName != null && !sectionName.isBlank())
                ? ("#" + sectionName.trim() + " • ")
                : "\uD83D\uDCCA Poll • ";
        String title = prefix + ghost + " voted on your poll";
        String cleanOption = (optionText != null && !optionText.isBlank()) ? optionText.trim() : "";
        String cleanQuestion = (pollQuestion != null && !pollQuestion.isBlank()) ? pollQuestion.trim() : "your poll";
        String body = cleanOption.isEmpty()
                ? cleanQuestion
                : ("\"" + cleanOption + "\" • " + cleanQuestion);
        if (body.length() > 140) {
            body = body.substring(0, 137) + "...";
        }

        Map<String, String> data = new HashMap<>();
        data.put("type", type);
        data.put("targetId", routeTargetId);
        data.put("chatMode", chatMode);
        data.put("senderName", ghost);
        if (sectionName != null && !sectionName.isBlank()) {
            data.put("sectionName", sectionName.trim());
        }

        deliverToUsers(List.of(author), type, title, body, routeTargetId, chatMode, ghost, data);
    }

    /**
     * Routes community/all-college chat messages so plain chat messages only send FCM phone push
     * notifications (keeping the in-app Bell list clean), while @mentions still appear in the Bell.
     */
    void deliverCommunityChatMessage(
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
        List<User> mentionBellRecipients = new ArrayList<>();
        List<User> pushOnlyRecipients = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        for (User u : rawRecipients) {
            if (u == null || u.getId() == null || !seenIds.add(u.getId())) {
                continue;
            }
            if (!allowsNotification(u, type, body)) {
                continue;
            }
            if (u.isNotifyMentionsAndReveals() && isUserMentioned(u, body)) {
                mentionBellRecipients.add(u);
            } else {
                pushOnlyRecipients.add(u);
            }
        }
        if (!mentionBellRecipients.isEmpty()) {
            deliverToUsers(mentionBellRecipients, type, title, body, targetId, chatMode, senderName, data);
        }
        if (!pushOnlyRecipients.isEmpty()) {
            deliverPushOnly(pushOnlyRecipients, type, title, body, targetId, data);
        }
    }

    /**
     * Sends FCM phone push notification only (used for plain chat messages so they do not flood
     * the in-app Bell Notifications list or Bell unread counter).
     */
    public void deliverPushOnly(
            List<User> rawRecipients,
            String type,
            String title,
            String body,
            String targetId,
            Map<String, String> data) {
        if (rawRecipients == null || rawRecipients.isEmpty()) {
            return;
        }
        Map<Long, User> uniqueRecipients = new LinkedHashMap<>();
        for (User u : rawRecipients) {
            if (u != null && u.getId() != null && allowsNotification(u, type, body)) {
                uniqueRecipients.putIfAbsent(u.getId(), u);
            }
        }
        if (uniqueRecipients.isEmpty()) {
            return;
        }
        String safeTitle = truncate(title, 155);
        String safeBody = truncate(body, 490);
        String eventKey = type + ":" + (targetId != null ? targetId : "0") + ":" + System.nanoTime();
        Map<String, String> fcmData = new HashMap<>(data != null ? data : Collections.emptyMap());
        fcmData.put("eventKey", eventKey);
        sendFcmMulticast(uniqueRecipients.values(), safeTitle, safeBody, fcmData, eventKey);
    }

    public static boolean isUserMentioned(User user, String body) {
        if (user == null || body == null || body.isBlank()) {
            return false;
        }
        String ghost = user.getGhostName();
        if (ghost == null || ghost.isBlank()) {
            return false;
        }
        return body.toLowerCase().contains("@" + ghost.trim().toLowerCase());
    }

    /**
     * Identifies legacy stored plain chat rows (DM, Ghost DM, Section chat, All-College chat)
     * so NotificationController excludes them from the in-app Bell list while preserving activity
     * alerts (likes, comments, reactions, polls, capsules, weird stories, reveals, mentions).
     */
    public static boolean isPlainChatMessageNotification(AppNotification n, User viewer) {
        if (n == null || n.getType() == null) {
            return false;
        }
        String type = n.getType().trim().toUpperCase();
        String title = n.getTitle() != null ? n.getTitle().trim() : "";
        String body = n.getBody() != null ? n.getBody() : "";

        if ("DM".equals(type)) {
            return title.startsWith("\uD83D\uDCAC ") && !title.contains(" reacted ");
        }
        if ("GHOST_CHAT".equals(type)) {
            return title.startsWith("\uD83D\uDC7B Ghost message from ");
        }
        if ("SECTION_CHAT".equals(type)) {
            boolean isActivity = title.contains(" reacted ")
                    || title.contains(" voted on your poll")
                    || title.contains("Weird Story")
                    || title.contains("Time Capsule")
                    || isUserMentioned(viewer, body);
            return title.startsWith("#") && !isActivity;
        }
        if ("COLLEGE_CHAT".equals(type)) {
            boolean isActivity = title.contains(" reacted ")
                    || title.contains(" voted on your poll")
                    || title.contains("Time Capsule")
                    || isUserMentioned(viewer, body);
            return title.startsWith("\uD83D\uDCE2 All College") && !isActivity;
        }
        return false;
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

        // Deduplicate recipients cleanly while filtering by each user's notification preferences
        Map<Long, User> uniqueRecipients = new LinkedHashMap<>();
        for (User u : rawRecipients) {
            if (u != null && u.getId() != null && allowsNotification(u, type, body)) {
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

        String eventKey = type + ":" + (targetId != null ? targetId : "0") + ":" + System.nanoTime();
        Map<String, String> fcmData = new HashMap<>(data != null ? data : Collections.emptyMap());
        fcmData.put("eventKey", eventKey);

        // Broadcast real-time STOMP notification for connected foreground clients
        for (AppNotification n : saved) {
            if (n.getRecipient() == null || n.getRecipient().getId() == null) {
                continue;
            }
            Map<String, Object> wsPayload = new HashMap<>();
            wsPayload.put("id", n.getId());
            wsPayload.put("eventKey", eventKey);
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

        sendFcmMulticast(uniqueRecipients.values(), safeTitle, safeBody, fcmData, eventKey);
    }

    boolean allowsNotification(User user, String type, String body) {
        if (user == null) {
            return false;
        }
        String norm = type != null ? type.trim().toUpperCase() : "";
        switch (norm) {
            case "SECTION_CHAT":
            case "COLLEGE_CHAT":
                if (user.isNotifySectionMessages()) {
                    return true;
                }
                if (user.isNotifyMentionsAndReveals() && isUserMentioned(user, body)) {
                    return true;
                }
                return false;
            case "DM":
            case "GHOST_CHAT":
                return user.isNotifyDirectMessages();
            case "REVEAL_REQUEST":
                return user.isNotifyMentionsAndReveals();
            default:
                return true;
        }
    }

    private void sendFcmMulticast(Collection<User> recipients, String title, String body, Map<String, String> data, String tagKey) {
        if (firebaseApp == null) {
            return;
        }
        Map<String, User> tokenToUser = new LinkedHashMap<>();
        List<String> soundTokens = new ArrayList<>();
        List<String> silentTokens = new ArrayList<>();
        for (User u : recipients) {
            if (u.getFcmToken() != null && !u.getFcmToken().isBlank()) {
                String tk = u.getFcmToken().trim();
                if (tokenToUser.putIfAbsent(tk, u) == null) {
                    if (u.isNotifySoundEnabled()) {
                        soundTokens.add(tk);
                    } else {
                        silentTokens.add(tk);
                    }
                }
            }
        }
        if (tokenToUser.isEmpty()) {
            return;
        }

        FirebaseMessaging messaging = FirebaseMessaging.getInstance(firebaseApp);
        sendFcmTokenBatches(messaging, soundTokens, tokenToUser, ANDROID_CHANNEL_ID, true, title, body, data, tagKey);
        sendFcmTokenBatches(messaging, silentTokens, tokenToUser, ANDROID_SILENT_CHANNEL_ID, false, title, body, data, tagKey);
    }

    private void sendFcmTokenBatches(
            FirebaseMessaging messaging,
            List<String> tokens,
            Map<String, User> tokenToUser,
            String channelId,
            boolean defaultSound,
            String title,
            String body,
            Map<String, String> data,
            String tagKey) {
        for (int i = 0; i < tokens.size(); i += FCM_BATCH_LIMIT) {
            List<String> batchTokens = tokens.subList(i, Math.min(i + FCM_BATCH_LIMIT, tokens.size()));
            MulticastMessage message = MulticastMessage.builder()
                    .addAllTokens(batchTokens)
                    .setNotification(Notification.builder()
                            .setTitle(title)
                            .setBody(body)
                            .build())
                    .setAndroidConfig(AndroidConfig.builder()
                            .setPriority(AndroidConfig.Priority.HIGH)
                            .setNotification(AndroidNotification.builder()
                                    .setChannelId(channelId)
                                    .setTag(tagKey)
                                    .setDefaultSound(defaultSound)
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

    public static String formatRealActorTag(User user) {
        if (user == null) {
            return "Someone";
        }
        String name = user.getRealName();
        if (name == null || name.isBlank() || "Student".equalsIgnoreCase(name.trim())) {
            name = (user.getGhostName() != null && !user.getGhostName().isBlank())
                    ? user.getGhostName().trim()
                    : "Someone";
        } else {
            name = name.trim();
        }
        String college = (user.getCollege() != null && user.getCollege().getName() != null)
                ? user.getCollege().getName().trim()
                : "";
        String section = (user.getPrimarySection() != null && user.getPrimarySection().getName() != null)
                ? user.getPrimarySection().getName().trim()
                : "";
        if (!college.isEmpty() && !section.isEmpty()) {
            return name + " (" + college + " • " + section + ")";
        } else if (!college.isEmpty()) {
            return name + " (" + college + ")";
        } else if (!section.isEmpty()) {
            return name + " (" + section + ")";
        }
        return name;
    }

    public static String cleanCommentSnippet(String content) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String text = content.trim();
        if (text.startsWith("[DIRECT|")) {
            int end = text.indexOf(']');
            if (end != -1) text = text.substring(end + 1).trim();
        } else if (text.startsWith("[DIRECT]")) {
            text = text.substring(8).trim();
        }
        text = text.replaceAll("\\[REPLY:\\d+]", "").trim();
        return truncate(text.replaceAll("\\s+", " "), 90);
    }

    public static String describeMessageTarget(String content, String messageType) {
        String type = messageType != null ? messageType.trim().toUpperCase() : "TEXT";
        if ("VIDEO".equals(type)) return "your video";
        if ("IMAGE".equals(type)) return "your photo";
        if ("AUDIO".equals(type) || "VOICE".equals(type)) return "your voice note";
        if ("STICKER".equals(type)) return "your sticker";
        if ("CAPSULE".equals(type)) return "your Time Capsule";
        if ("STORY".equals(type) || (content != null && content.startsWith("[STORY]"))) return "your Weird Story";
        if ("POST_SHARE".equals(type) || (content != null && content.contains("[POST_SHARE]"))) {
            return "your shared post";
        }
        return "your message";
    }

    private static String stripPostPrefixes(String content) {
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
        return text.replaceAll("\\s+", " ").trim();
    }

    public static String resolvePostMediaNoun(String postContent, String mediaType, boolean hasVideo, boolean hasImage) {
        String stripped = stripPostPrefixes(postContent);
        if ("VIDEO".equalsIgnoreCase(mediaType) || hasVideo || stripped.equalsIgnoreCase("Shared a video")) {
            return "video";
        }
        if ("IMAGE".equalsIgnoreCase(mediaType) || hasImage || stripped.equalsIgnoreCase("Shared a photo")) {
            return "photo";
        }
        return "post";
    }

    public static String cleanPostSnippet(String content) {
        String text = stripPostPrefixes(content);
        if (text.isEmpty()
                || text.equalsIgnoreCase("Shared a photo")
                || text.equalsIgnoreCase("Shared a video")) {
            return "";
        }
        return truncate(text, 90);
    }

    public static String formatChatPreview(String content, String messageType) {
        String type = messageType != null ? messageType.trim().toUpperCase() : "TEXT";
        if ("IMAGE".equals(type)) return "\uD83D\uDCF7 Sent an image";
        if ("VIDEO".equals(type)) return "\uD83C\uDFA5 Sent a video";
        if ("AUDIO".equals(type) || "VOICE".equals(type)) return "\uD83C\uDFA4 Sent a voice message";
        if ("STICKER".equals(type)) return "\uD83E\uDE75 Sent a sticker";
        if ("CAPSULE".equals(type)) return "\u23F3 Sent a Time Capsule";
        if ("STORY".equals(type) || (content != null && content.startsWith("[STORY]"))) {
            return "\uD83D\uDCD6 Started a Weird Story";
        }
        if ("POST_SHARE".equals(type) || (content != null && content.contains("[POST_SHARE]"))) {
            return "\uD83D\uDD01 Shared a post";
        }
        if ("REVEAL_REQUEST".equals(type)) return "\uD83C\uDFAD Sent an identity reveal request";
        if (content == null || content.isBlank()) return "Sent a new message";
        return truncate(content.replaceAll("\\s+", " ").trim(), 100);
    }

    public static String formatReactionPreview(String content, String messageType) {
        String type = messageType != null ? messageType.trim().toUpperCase() : "TEXT";
        if ("IMAGE".equals(type)) return "Tap to view your photo";
        if ("VIDEO".equals(type)) return "Tap to view your video";
        if ("AUDIO".equals(type) || "VOICE".equals(type)) return "Tap to listen to your voice note";
        if ("STICKER".equals(type)) return "Tap to view your sticker";
        if ("CAPSULE".equals(type)) return "Tap to view your Time Capsule";
        if ("STORY".equals(type) || (content != null && content.startsWith("[STORY]"))) {
            return "Tap to read your Weird Story";
        }
        if ("POST_SHARE".equals(type) || (content != null && content.contains("[POST_SHARE]"))) {
            return "Tap to view your shared post";
        }
        if ("REVEAL_REQUEST".equals(type)) return "Tap to view reveal request";
        if (content == null || content.isBlank()) return "Tap to view message";
        return truncate(content.replaceAll("\\s+", " ").trim(), 100);
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return "";
        if (s.length() <= maxLen) return s;
        return s.substring(0, Math.max(0, maxLen - 3)) + "...";
    }
}
