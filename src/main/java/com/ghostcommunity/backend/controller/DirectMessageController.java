package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.DirectMessage;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.repository.DirectMessageRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.ChatReplyHelper;
import com.ghostcommunity.backend.service.TimeCapsuleHelper;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/dm")
@RequiredArgsConstructor
public class DirectMessageController {

    private final DirectMessageRepository dmRepository;
    private final UserRepository userRepository;
    private final SimpMessagingTemplate messagingTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.service.NotificationService notificationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.service.PresenceService presenceService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.repository.BlockRepository blockRepository;

    // DTO for inbox list items
    record InboxDto(
        Long partnerId,
        String partnerGhostName,
        String partnerRealName,
        String partnerProfileImageUrl,
        String partnerSection,
        String partnerGender,
        String lastMessage,
        String lastMessageType,
        @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", timezone = "UTC")
        java.time.LocalDateTime lastMessageTime,
        String chatMode,
        long unreadCount,
        boolean partnerOnline,
        boolean lastMessageSentByMe
    ) {}

    // GET /api/dm/unread-count
    @GetMapping("/unread-count")
    public ResponseEntity<?> getUnreadCounts() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        long directUnread = dmRepository.countTotalUnreadByMode(myId, "DIRECT");
        long ghostUnread = dmRepository.countTotalUnreadByMode(myId, "GHOST");
        long totalUnread = dmRepository.countTotalUnread(myId);
        if (totalUnread < directUnread + ghostUnread) {
            totalUnread = directUnread + ghostUnread;
        }

        return ResponseEntity.ok(Map.of(
                "totalUnread", totalUnread,
                "directUnread", directUnread,
                "ghostUnread", ghostUnread
        ));
    }

    // POST /api/dm/{userId}/read?mode=DIRECT or ?mode=GHOST
    @PostMapping("/{userId}/read")
    public ResponseEntity<?> markAsRead(
            @PathVariable Long userId,
            @RequestParam(defaultValue = "DIRECT") String mode) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        int marked = dmRepository.markMessagesAsRead(myId, userId, mode);
        if (marked > 0) {
            broadcastDmReadReceipt(myId, userId, mode);
        }
        return ResponseEntity.ok(Map.of("success", true, "markedCount", marked));
    }

    // GET /api/dm/{userId}/presence
    @GetMapping("/{userId}/presence")
    public ResponseEntity<?> getPartnerPresence(@PathVariable Long userId) {
        boolean isOnline = presenceService != null && presenceService.isUserOnline(userId);
        return ResponseEntity.ok(Map.of(
                "userId", userId,
                "isOnline", isOnline
        ));
    }

    // WebSocket typing indicator for Direct & Ghost chats: /app/dm.typing.{partnerId}
    @MessageMapping("/dm.typing.{partnerId}")
    public void handleDmTyping(
            @DestinationVariable Long partnerId,
            @Payload(required = false) Map<String, Object> body,
            Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UserDetailsImpl userDetails)) {
            return;
        }
        User sender = userRepository.findById(userDetails.getId()).orElse(null);
        if (sender == null || partnerId == null) return;

        if (presenceService != null) {
            presenceService.updateActivity(sender.getId(),
                    sender.getPrimarySection() != null ? sender.getPrimarySection().getId() : null);
        }

        boolean isTyping = body != null && Boolean.TRUE.equals(body.get("isTyping"));
        String rawMode = body != null && body.get("chatMode") != null ? body.get("chatMode").toString() : "DIRECT";
        String cleanMode = "GHOST".equalsIgnoreCase(rawMode) ? "GHOST" : "DIRECT";
        boolean isGhost = "GHOST".equals(cleanMode);

        Map<String, Object> typingPayload = new HashMap<>();
        typingPayload.put("action", "TYPING");
        typingPayload.put("senderId", sender.getId());
        typingPayload.put("isTyping", isTyping);
        typingPayload.put("chatMode", cleanMode);
        typingPayload.put("displayName", ChatReplyHelper.resolveDmDisplayName(sender, isGhost));
        messagingTemplate.convertAndSend("/topic/user/" + partnerId, (Object) typingPayload);
    }

    private void broadcastDmReadReceipt(Long readerId, Long partnerId, String mode) {
        String cleanMode = (mode != null && mode.equalsIgnoreCase("GHOST")) ? "GHOST" : "DIRECT";
        Map<String, Object> receipt = new HashMap<>();
        receipt.put("action", "DM_READ");
        receipt.put("readerId", readerId);
        receipt.put("partnerId", partnerId);
        receipt.put("chatMode", cleanMode);
        receipt.put("readAt", java.time.Instant.now().toString());
        messagingTemplate.convertAndSend("/topic/user/" + partnerId, (Object) receipt);
    }

    // GET /api/dm/inbox?mode=DIRECT or ?mode=GHOST
    @GetMapping("/inbox")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ResponseEntity<?> getInbox(@RequestParam(defaultValue = "DIRECT") String mode) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        List<DirectMessage> allMessages = dmRepository.findAllUserMessagesByMode(myId, mode);

        Set<Long> blockedIds = Collections.emptySet();
        if (blockRepository != null) {
            try {
                List<Long> rawBlocked = blockRepository.findBlockedIdsByBlockerId(myId);
                if (rawBlocked != null && !rawBlocked.isEmpty()) {
                    blockedIds = new HashSet<>(rawBlocked);
                }
            } catch (Exception ignored) {}
        }

        // Keep only the latest message per partner (hiding blocked partners)
        Map<Long, DirectMessage> latestPerPartner = new LinkedHashMap<>();
        for (DirectMessage m : allMessages) {
            Long partnerId = m.getSender().getId().equals(myId) ? m.getReceiver().getId() : m.getSender().getId();
            if (blockedIds.contains(partnerId)) {
                continue;
            }
            latestPerPartner.putIfAbsent(partnerId, m);
        }

        List<InboxDto> inbox = new ArrayList<>();
        for (Map.Entry<Long, DirectMessage> entry : latestPerPartner.entrySet()) {
            Long partnerId = entry.getKey();
            DirectMessage m = entry.getValue();
            User partner = m.getSender().getId().equals(partnerId) ? m.getSender() : m.getReceiver();

            boolean isGhostMode = "GHOST".equalsIgnoreCase(mode);
            String realName = (partner.getRealName() != null && !partner.getRealName().isBlank() && !partner.getRealName().equalsIgnoreCase("Student"))
                    ? partner.getRealName()
                    : partner.getGhostName();
            String profilePic = partner.getProfileImageUrl() != null ? partner.getProfileImageUrl() : "";

            long unread = dmRepository.countUnreadMessagesFromPartner(myId, partnerId, mode);

            boolean isLockedForMe = TimeCapsuleHelper.isLockedForViewer(
                    m.getUnlockAt(),
                    m.getSender() != null ? m.getSender().getId() : null,
                    myId,
                    Instant.now());
            String previewContent = isLockedForMe ? "\u23F3 Time Capsule" : m.getContent();
            String previewType = isLockedForMe ? TimeCapsuleHelper.CAPSULE_TYPE : m.getMessageType();

            inbox.add(new InboxDto(
                    partner.getId(),
                    partner.getGhostName(),
                    isGhostMode ? partner.getGhostName() : realName,
                    isGhostMode ? "" : profilePic,
                    partner.getPrimarySection() != null ? partner.getPrimarySection().getName() : "",
                    partner.getGender(),
                    previewContent,
                    previewType,
                    m.getCreatedAt(),
                    m.getChatMode(),
                    unread,
                    presenceService != null && presenceService.isUserOnline(partnerId),
                    m.getSender() != null && myId.equals(m.getSender().getId())
            ));
        }

        return ResponseEntity.ok(inbox);
    }

    // GET /api/dm/{userId}?mode=DIRECT or ?mode=GHOST
    @GetMapping("/{userId}")
    public ResponseEntity<?> getHistory(
            @PathVariable Long userId,
            @RequestParam(defaultValue = "DIRECT") String mode) {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        // Mark messages as read automatically upon opening history
        int marked = dmRepository.markMessagesAsRead(myId, userId, mode);
        if (marked > 0) {
            broadcastDmReadReceipt(myId, userId, mode);
        }

        List<DirectMessage> history = dmRepository.findChatHistoryByMode(myId, userId, mode);
        Map<Long, DirectMessage> historyById = new HashMap<>();
        for (DirectMessage dmItem : history) {
            if (dmItem.getId() != null) {
                historyById.put(dmItem.getId(), dmItem);
            }
        }

        Instant now = Instant.now();
        List<ChatResponsePayload> payloads = history.stream().map(m -> {
            boolean isGhost = "GHOST".equalsIgnoreCase(m.getChatMode()) || "GHOST".equalsIgnoreCase(mode);
            User sender = m.getSender();
            String displayName = ChatReplyHelper.resolveDmDisplayName(sender, isGhost);
            ChatResponsePayload.ChatResponsePayloadBuilder builder = ChatResponsePayload.builder()
                    .messageId(m.getId())
                    .senderId(sender.getId())
                    .ghostName(displayName)
                    .primarySection(sender.getPrimarySection() != null ? sender.getPrimarySection().getName() : "")
                    .gender(sender.getGender())
                    .reactions(aggregateEmojiCounts(parseUserReactions(m.getReactionsJson())))
                    .createdAt(m.getCreatedAt())
                    .isSeen(Boolean.TRUE.equals(m.getIsRead()))
                    .isMe(sender.getId().equals(myId))
                    .chatMode(isGhost ? "GHOST" : "DIRECT");
            TimeCapsuleHelper.applyCapsuleToBuilder(
                    builder,
                    m.getUnlockAt(),
                    m.getCapsuleTitle(),
                    m.getContent(),
                    m.getMessageType(),
                    sender.getId(),
                    myId,
                    now);
            com.ghostcommunity.backend.service.ChatReplyHelper.applyDirectReplyToBuilder(builder, m, isGhost, historyById);
            return builder.build();
        }).toList();

        return ResponseEntity.ok(payloads);
    }

    // POST /api/dm/{userId}?mode=DIRECT or ?mode=GHOST
    @PostMapping("/{userId}")
    public ResponseEntity<?> sendMessage(
            @PathVariable Long userId,
            @RequestParam(defaultValue = "DIRECT") String mode,
            @RequestBody Map<String, String> request) {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User sender = userRepository.findById(userDetails.getId()).orElseThrow();
        User receiver = userRepository.findById(userId).orElseThrow();

        if (blockRepository != null
                && (blockRepository.existsByBlockerIdAndBlockedId(receiver.getId(), sender.getId())
                        || blockRepository.existsByBlockerIdAndBlockedId(sender.getId(), receiver.getId()))) {
            return ResponseEntity.status(403).body(Map.of("message", "Unable to send message to this user."));
        }

        String cleanMode = (mode != null && mode.equalsIgnoreCase("GHOST")) ? "GHOST" : "DIRECT";
        boolean isGhost = "GHOST".equalsIgnoreCase(cleanMode);
        Long requestedReplyId = com.ghostcommunity.backend.service.ChatReplyHelper.parseReplyId(request.get("replyToMessageId"));
        var resolvedReply = com.ghostcommunity.backend.service.ChatReplyHelper.resolveDirectReply(
                requestedReplyId != null ? dmRepository.findById(requestedReplyId) : Optional.empty(),
                sender.getId(),
                receiver.getId(),
                isGhost,
                requestedReplyId,
                request.get("replyToSender"),
                request.get("replyToPreview"),
                request.get("replyToType")
        );

        Instant unlockAt;
        String capsuleTitle;
        try {
            unlockAt = TimeCapsuleHelper.parseAndValidateUnlockAt(request.get("unlockAt"));
            capsuleTitle = TimeCapsuleHelper.sanitizeTitle(request.get("capsuleTitle"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }

        DirectMessage dm = DirectMessage.builder()
                .sender(sender)
                .receiver(receiver)
                .content(request.get("content"))
                .messageType(request.getOrDefault("messageType", "TEXT"))
                .chatMode(cleanMode)
                .replyToMessageId(resolvedReply.messageId())
                .replyToSender(resolvedReply.sender())
                .replyToPreview(resolvedReply.preview())
                .replyToType(resolvedReply.type())
                .unlockAt(unlockAt)
                .capsuleTitle(capsuleTitle)
                .capsuleUnlockedNotified(unlockAt != null ? Boolean.FALSE : null)
                .build();

        dmRepository.save(dm);

        String senderDisplayName = ChatReplyHelper.resolveDmDisplayName(sender, isGhost);
        Instant now = Instant.now();
        String secName = sender.getPrimarySection() != null ? sender.getPrimarySection().getName() : "";

        ChatResponsePayload senderPayload;
        if (dm.getUnlockAt() != null) {
            ChatResponsePayload.ChatResponsePayloadBuilder receiverBuilder = ChatResponsePayload.builder()
                    .messageId(dm.getId())
                    .senderId(sender.getId())
                    .ghostName(senderDisplayName)
                    .primarySection(secName)
                    .gender(sender.getGender())
                    .createdAt(dm.getCreatedAt())
                    .isSeen(false)
                    .chatMode(cleanMode)
                    .replyToMessageId(dm.getReplyToMessageId())
                    .replyToSender(dm.getReplyToSender())
                    .replyToPreview(dm.getReplyToPreview())
                    .replyToType(dm.getReplyToType());
            TimeCapsuleHelper.applyCapsuleToBuilder(
                    receiverBuilder,
                    dm.getUnlockAt(),
                    dm.getCapsuleTitle(),
                    dm.getContent(),
                    dm.getMessageType(),
                    sender.getId(),
                    receiver.getId(),
                    now);
            ChatResponsePayload receiverPayload = receiverBuilder.build();

            ChatResponsePayload.ChatResponsePayloadBuilder senderBuilder = ChatResponsePayload.builder()
                    .messageId(dm.getId())
                    .senderId(sender.getId())
                    .ghostName(senderDisplayName)
                    .primarySection(secName)
                    .gender(sender.getGender())
                    .createdAt(dm.getCreatedAt())
                    .isSeen(false)
                    .isMe(true)
                    .chatMode(cleanMode)
                    .replyToMessageId(dm.getReplyToMessageId())
                    .replyToSender(dm.getReplyToSender())
                    .replyToPreview(dm.getReplyToPreview())
                    .replyToType(dm.getReplyToType());
            TimeCapsuleHelper.applyCapsuleToBuilder(
                    senderBuilder,
                    dm.getUnlockAt(),
                    dm.getCapsuleTitle(),
                    dm.getContent(),
                    dm.getMessageType(),
                    sender.getId(),
                    sender.getId(),
                    now);
            senderPayload = senderBuilder.build();

            // Broadcast to each user's topic with viewer-specific capsule visibility (locked for receiver, visible for sender)
            messagingTemplate.convertAndSend("/topic/user/" + receiver.getId(), receiverPayload);
            if (!sender.getId().equals(receiver.getId())) {
                messagingTemplate.convertAndSend("/topic/user/" + sender.getId(), senderPayload);
            }
        } else {
            senderPayload = ChatResponsePayload.builder()
                    .messageId(dm.getId())
                    .senderId(sender.getId())
                    .content(dm.getContent())
                    .messageType(dm.getMessageType())
                    .ghostName(senderDisplayName)
                    .primarySection(secName)
                    .gender(sender.getGender())
                    .createdAt(dm.getCreatedAt())
                    .isSeen(false)
                    .chatMode(cleanMode)
                    .replyToMessageId(dm.getReplyToMessageId())
                    .replyToSender(dm.getReplyToSender())
                    .replyToPreview(dm.getReplyToPreview())
                    .replyToType(dm.getReplyToType())
                    .build();
            messagingTemplate.convertAndSend("/topic/user/" + receiver.getId(), senderPayload);
            messagingTemplate.convertAndSend("/topic/user/" + sender.getId(), senderPayload);
        }

        if (notificationService != null && !receiver.getId().equals(sender.getId())) {
            if (dm.getUnlockAt() != null) {
                notificationService.notifyDirectCapsuleEvent(
                        sender.getId(),
                        receiver.getId(),
                        senderDisplayName,
                        cleanMode,
                        dm.getMessageType(),
                        dm.getCapsuleTitle(),
                        dm.getUnlockAt(),
                        false);
            } else {
                notificationService.notifyDirectMessage(
                        sender.getId(),
                        receiver.getId(),
                        senderDisplayName,
                        cleanMode,
                        dm.getContent(),
                        dm.getMessageType());
            }
        }

        return ResponseEntity.ok(senderPayload);
    }

    // GET /api/dm/capsule/{messageId}/reveal
    @GetMapping("/capsule/{messageId}/reveal")
    public ResponseEntity<?> revealDirectCapsule(@PathVariable Long messageId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        DirectMessage dm = dmRepository.findById(messageId).orElse(null);
        if (dm == null || dm.getSender() == null || dm.getReceiver() == null) {
            return ResponseEntity.notFound().build();
        }
        boolean isParticipant = dm.getSender().getId().equals(myId) || dm.getReceiver().getId().equals(myId);
        if (!isParticipant) {
            return ResponseEntity.status(403).body(Map.of("message", "Forbidden"));
        }

        Instant now = Instant.now();
        if (TimeCapsuleHelper.isLockedForViewer(dm.getUnlockAt(), dm.getSender().getId(), myId, now)) {
            return ResponseEntity.status(425).body(Map.of(
                    "locked", true,
                    "unlockAt", dm.getUnlockAt().toString(),
                    "serverTime", now.toString()
            ));
        }

        boolean isGhost = "GHOST".equalsIgnoreCase(dm.getChatMode());
        User sender = dm.getSender();
        String displayName = ChatReplyHelper.resolveDmDisplayName(sender, isGhost);
        ChatResponsePayload.ChatResponsePayloadBuilder builder = ChatResponsePayload.builder()
                .action("CAPSULE_UNLOCK")
                .messageId(dm.getId())
                .senderId(sender.getId())
                .ghostName(displayName)
                .primarySection(sender.getPrimarySection() != null ? sender.getPrimarySection().getName() : "")
                .gender(sender.getGender())
                .reactions(aggregateEmojiCounts(parseUserReactions(dm.getReactionsJson())))
                .createdAt(dm.getCreatedAt())
                .isSeen(Boolean.TRUE.equals(dm.getIsRead()))
                .isMe(sender.getId().equals(myId))
                .chatMode(isGhost ? "GHOST" : "DIRECT");
        TimeCapsuleHelper.applyCapsuleToBuilder(
                builder,
                dm.getUnlockAt(),
                dm.getCapsuleTitle(),
                dm.getContent(),
                dm.getMessageType(),
                sender.getId(),
                myId,
                now);
        com.ghostcommunity.backend.service.ChatReplyHelper.applyDirectReplyToBuilder(builder, dm, isGhost, Collections.emptyMap());
        return ResponseEntity.ok(builder.build());
    }

    // POST /api/dm/{userId}/accept-reveal
    @PostMapping("/{userId}/accept-reveal")
    public ResponseEntity<?> acceptReveal(@PathVariable Long userId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User me = userRepository.findById(userDetails.getId()).orElseThrow();
        User partner = userRepository.findById(userId).orElseThrow();

        // 1. Convert all past GHOST messages to DIRECT
        dmRepository.revealIdentities(me.getId(), partner.getId());

        // 2. Insert a SYSTEM message so both users see the milestone
        DirectMessage sysMsg = DirectMessage.builder()
                .sender(me)
                .receiver(partner)
                .content("Identities Revealed! " + me.getRealName() + " and " + partner.getRealName() + " can now see each other.")
                .messageType("SYSTEM")
                .chatMode("DIRECT")
                .build();
        dmRepository.save(sysMsg);

        // 3. Broadcast to WebSockets to force UI update
        ChatResponsePayload payload = ChatResponsePayload.builder()
                .messageId(sysMsg.getId())
                .senderId(me.getId())
                .content(sysMsg.getContent())
                .messageType("SYSTEM")
                .ghostName("SYSTEM")
                .primarySection("")
                .gender("")
                .createdAt(sysMsg.getCreatedAt())
                .chatMode("DIRECT")
                .build();

        messagingTemplate.convertAndSend("/topic/user/" + partner.getId(), payload);
        messagingTemplate.convertAndSend("/topic/user/" + me.getId(), payload);

        if (notificationService != null && !me.getId().equals(partner.getId())) {
            String acceptorName = (me.getRealName() != null && !me.getRealName().isBlank() && !me.getRealName().equalsIgnoreCase("Student"))
                    ? me.getRealName()
                    : me.getGhostName();
            notificationService.notifyIdentityRevealed(me.getId(), partner.getId(), acceptorName);
        }

        return ResponseEntity.ok(payload);
    }

    // POST /api/dm/{userId}/reject-reveal
    @PostMapping("/{userId}/reject-reveal")
    public ResponseEntity<?> rejectReveal(@PathVariable Long userId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User me = userRepository.findById(userDetails.getId()).orElseThrow();
        User partner = userRepository.findById(userId).orElseThrow();

        // 1. Insert a SYSTEM message notifying that the reveal was declined so the REVEAL_REQUEST unread badge disappears
        DirectMessage sysMsg = DirectMessage.builder()
                .sender(me)
                .receiver(partner)
                .content("Identity reveal request was declined.")
                .messageType("SYSTEM")
                .chatMode("GHOST")
                .build();
        dmRepository.save(sysMsg);

        // 2. Broadcast to WebSockets to force UI update for both users
        ChatResponsePayload payload = ChatResponsePayload.builder()
                .messageId(sysMsg.getId())
                .senderId(me.getId())
                .content(sysMsg.getContent())
                .messageType("SYSTEM")
                .ghostName("SYSTEM")
                .primarySection("")
                .gender("")
                .createdAt(sysMsg.getCreatedAt())
                .chatMode("GHOST")
                .build();

        messagingTemplate.convertAndSend("/topic/user/" + partner.getId(), payload);
        messagingTemplate.convertAndSend("/topic/user/" + me.getId(), payload);

        if (notificationService != null && !me.getId().equals(partner.getId())) {
            String declinerGhost = (me.getGhostName() != null && !me.getGhostName().isBlank())
                    ? me.getGhostName()
                    : "Ghost";
            notificationService.notifyIdentityRevealDeclined(me.getId(), partner.getId(), declinerGhost);
        }

        return ResponseEntity.ok(payload);
    }

    // DELETE /api/dm/message/{messageId}?forEveryone=true|false
    @DeleteMapping("/message/{messageId}")
    public ResponseEntity<?> deleteMessage(
            @PathVariable Long messageId,
            @RequestParam(defaultValue = "false") boolean forEveryone) {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        DirectMessage m = dmRepository.findById(messageId).orElse(null);
        if (m == null) {
            return ResponseEntity.ok(Map.of("message", "Message already deleted"));
        }

        boolean isSender = m.getSender().getId().equals(myId);
        boolean isReceiver = m.getReceiver().getId().equals(myId);

        if (!isSender && !isReceiver) {
            return ResponseEntity.status(403).body("Error: Not authorized to delete this message.");
        }

        Long partnerId = isSender ? m.getReceiver().getId() : m.getSender().getId();

        if (forEveryone) {
            // WhatsApp rule: Only sender can delete for everyone
            if (!isSender) {
                return ResponseEntity.badRequest().body("Error: Only the sender can delete for everyone.");
            }
            dmRepository.delete(m);

            // Broadcast DELETE event via WebSocket to both sender and receiver
            String deleteMode = "GHOST".equalsIgnoreCase(m.getChatMode()) ? "GHOST" : "DIRECT";
            String deleteJson = "{\"action\":\"DELETE\",\"messageId\":" + messageId + ",\"chatMode\":\"" + deleteMode + "\"}";
            messagingTemplate.convertAndSend("/topic/user/" + myId, (Object) deleteJson);
            messagingTemplate.convertAndSend("/topic/user/" + partnerId, (Object) deleteJson);

            return ResponseEntity.ok(Map.of("message", "Deleted for everyone."));
        } else {
            // Delete for me
            if (isSender) {
                m.setDeletedBySender(true);
            }
            if (isReceiver) {
                m.setDeletedByReceiver(true);
            }

            // If both users deleted it, purge it completely from DB
            if (Boolean.TRUE.equals(m.getDeletedBySender()) && Boolean.TRUE.equals(m.getDeletedByReceiver())) {
                dmRepository.delete(m);
            } else {
                dmRepository.save(m);
            }

            return ResponseEntity.ok(Map.of("message", "Deleted for me."));
        }
    }

    // DELETE /api/dm/{partnerId}/clear?mode=DIRECT|GHOST&forEveryone=true|false
    // DELETE /api/dm/{partnerId}/clear?mode=DIRECT|GHOST
    @DeleteMapping("/{partnerId}/clear")
    public ResponseEntity<?> clearChat(
            @PathVariable Long partnerId,
            @RequestParam(defaultValue = "DIRECT") String mode) {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        List<DirectMessage> messages = dmRepository.findAllMessagesBetweenUsers(myId, partnerId, mode);

        // Always Clear for me only: mark all as deleted for current user
        List<DirectMessage> toDelete = new ArrayList<>();
        List<DirectMessage> toUpdate = new ArrayList<>();

        for (DirectMessage m : messages) {
            if (m.getSender().getId().equals(myId)) {
                m.setDeletedBySender(true);
            }
            if (m.getReceiver().getId().equals(myId)) {
                m.setDeletedByReceiver(true);
            }

            if (Boolean.TRUE.equals(m.getDeletedBySender()) && Boolean.TRUE.equals(m.getDeletedByReceiver())) {
                toDelete.add(m);
            } else {
                toUpdate.add(m);
            }
        }

        if (!toDelete.isEmpty()) {
            dmRepository.deleteAll(toDelete);
        }
        if (!toUpdate.isEmpty()) {
            dmRepository.saveAll(toUpdate);
        }

        return ResponseEntity.ok(Map.of("message", "Chat cleared for you successfully."));
    }

    /** POST /api/dm/message/{messageId}/react  Body: { "emoji": "❤️" } */
    @PostMapping("/message/{messageId}/react")
    public ResponseEntity<?> reactToMessage(
            @PathVariable Long messageId,
            @RequestBody Map<String, String> body) {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User user = userRepository.findById(userDetails.getId()).orElseThrow();
        DirectMessage dm = dmRepository.findById(messageId)
                .orElseThrow(() -> new RuntimeException("Direct message not found"));

        boolean isSender = dm.getSender().getId().equals(user.getId());
        boolean isReceiver = dm.getReceiver().getId().equals(user.getId());
        if (!isSender && !isReceiver) {
            return ResponseEntity.status(403).body(Map.of("message", "Not authorized to react to this message"));
        }

        String emoji = body != null ? body.get("emoji") : null;
        if (emoji == null || emoji.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Emoji required"));
        }
        emoji = emoji.trim();

        Map<String, String> userReactions = parseUserReactions(dm.getReactionsJson());
        String uidKey = String.valueOf(user.getId());
        String previous = userReactions.get(uidKey);
        boolean addedOrUpdated;
        if (emoji.equals(previous)) {
            userReactions.remove(uidKey);
            addedOrUpdated = false;
        } else {
            userReactions.put(uidKey, emoji);
            addedOrUpdated = true;
        }

        dm.setReactionsJson(serializeUserReactions(userReactions));
        dmRepository.save(dm);

        Map<String, Long> emojiCounts = aggregateEmojiCounts(userReactions);
        Map<String, Object> payload = new HashMap<>();
        payload.put("action", "REACTION");
        payload.put("messageId", dm.getId());
        payload.put("reactions", emojiCounts);
        payload.put("chatMode", "GHOST".equalsIgnoreCase(dm.getChatMode()) ? "GHOST" : "DIRECT");

        Long partnerId = isSender ? dm.getReceiver().getId() : dm.getSender().getId();
        messagingTemplate.convertAndSend("/topic/user/" + user.getId(), (Object) payload);
        messagingTemplate.convertAndSend("/topic/user/" + partnerId, (Object) payload);

        if (notificationService != null && addedOrUpdated && !isSender) {
            boolean isGhost = "GHOST".equalsIgnoreCase(dm.getChatMode());
            String cleanMode = isGhost ? "GHOST" : "DIRECT";
            String reactorName = isGhost
                    ? (user.getGhostName() != null && !user.getGhostName().isBlank() ? user.getGhostName() : "Ghost")
                    : (user.getRealName() != null && !user.getRealName().isBlank() && !user.getRealName().equalsIgnoreCase("Student")
                            ? user.getRealName()
                            : user.getGhostName());

            boolean isLockedCapsule = TimeCapsuleHelper.isLockedForAll(dm.getUnlockAt(), Instant.now());
            notificationService.notifyMessageReaction(
                    cleanMode,
                    dm.getSender().getId(),
                    user.getId(),
                    reactorName,
                    emoji,
                    isLockedCapsule ? null : dm.getContent(),
                    isLockedCapsule ? TimeCapsuleHelper.CAPSULE_TYPE : dm.getMessageType(),
                    user.getId(),
                    null);
        }

        return ResponseEntity.ok(payload);
    }

    private Map<String, String> parseUserReactions(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return map;
        }
        for (String entry : raw.split(";")) {
            if (entry.isBlank()) continue;
            int eq = entry.indexOf('=');
            if (eq <= 0) continue;
            String uid = entry.substring(0, eq).trim();
            String b64 = entry.substring(eq + 1).trim();
            try {
                String emoji = new String(Base64.getDecoder().decode(b64), java.nio.charset.StandardCharsets.UTF_8);
                if (!emoji.isBlank()) {
                    map.put(uid, emoji);
                }
            } catch (Exception ignored) {}
        }
        return map;
    }

    private String serializeUserReactions(Map<String, String> userReactions) {
        if (userReactions == null || userReactions.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : userReactions.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            if (sb.length() > 0) sb.append(';');
            String b64 = Base64.getEncoder().encodeToString(
                    entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            sb.append(entry.getKey()).append('=').append(b64);
        }
        return sb.toString();
    }

    private Map<String, Long> aggregateEmojiCounts(Map<String, String> userReactions) {
        Map<String, Long> counts = new LinkedHashMap<>();
        if (userReactions == null || userReactions.isEmpty()) {
            return counts;
        }
        for (String emoji : userReactions.values()) {
            counts.put(emoji, counts.getOrDefault(emoji, 0L) + 1L);
        }
        return counts;
    }
}
