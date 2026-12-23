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
        boolean lastMessageSentByMe,
        String threadKey,
        boolean partnerRealKnown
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

    public ResponseEntity<?> markAsRead(Long userId, String mode) {
        return markAsRead(userId, mode, null);
    }

    // POST /api/dm/{userId}/read?mode=DIRECT or ?mode=GHOST&threadKey=...
    @PostMapping("/{userId}/read")
    public ResponseEntity<?> markAsRead(
            @PathVariable Long userId,
            @RequestParam(defaultValue = "DIRECT") String mode,
            @RequestParam(required = false) String threadKey) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        String cleanThreadKey = ChatReplyHelper.resolveDmThreadKey(mode, threadKey, myId, userId);
        int marked = (threadKey != null && !threadKey.isBlank())
                ? dmRepository.markMessagesAsReadByThread(myId, userId, mode, cleanThreadKey)
                : dmRepository.markMessagesAsRead(myId, userId, mode);
        if (marked > 0) {
            broadcastDmReadReceipt(myId, userId, mode, cleanThreadKey);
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
        String rawThreadKey = body != null && body.get("threadKey") != null ? body.get("threadKey").toString() : null;
        String cleanThreadKey = ChatReplyHelper.resolveDmThreadKey(cleanMode, rawThreadKey, sender.getId(), partnerId);
        boolean partnerKnowsReal = !"GHOST".equals(cleanMode)
                || ChatReplyHelper.isInitiatorViewingTarget(cleanThreadKey, partnerId, sender.getId());

        Map<String, Object> typingPayload = new HashMap<>();
        typingPayload.put("action", "TYPING");
        typingPayload.put("senderId", sender.getId());
        typingPayload.put("isTyping", isTyping);
        typingPayload.put("chatMode", cleanMode);
        typingPayload.put("threadKey", cleanThreadKey);
        typingPayload.put("partnerRealKnown", partnerKnowsReal);
        typingPayload.put("displayName", ChatReplyHelper.resolveDmDisplayNameForViewer(sender, partnerId, cleanMode, cleanThreadKey));
        messagingTemplate.convertAndSend("/topic/user/" + partnerId, (Object) typingPayload);
    }

    private void broadcastDmReadReceipt(Long readerId, Long partnerId, String mode, String threadKey) {
        String cleanMode = (mode != null && mode.equalsIgnoreCase("GHOST")) ? "GHOST" : "DIRECT";
        String cleanThreadKey = ChatReplyHelper.normalizeDmThreadKey(cleanMode, threadKey);
        Map<String, Object> receipt = new HashMap<>();
        receipt.put("action", "DM_READ");
        receipt.put("readerId", readerId);
        receipt.put("partnerId", partnerId);
        receipt.put("chatMode", cleanMode);
        receipt.put("threadKey", cleanThreadKey);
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

        // Keep the latest message per (partnerId, threadKey), hiding blocked partners
        Map<String, DirectMessage> latestPerThread = new LinkedHashMap<>();
        Map<Long, Set<String>> threadKeysPerPartner = new HashMap<>();
        Map<String, Long> unreadPerThread = new HashMap<>();
        for (DirectMessage m : allMessages) {
            Long partnerId = m.getSender().getId().equals(myId) ? m.getReceiver().getId() : m.getSender().getId();
            if (blockedIds.contains(partnerId)) {
                continue;
            }
            String tKey = ChatReplyHelper.normalizeDmThreadKey(mode, m.getThreadKey());
            String bucket = partnerId + "|" + tKey;
            latestPerThread.putIfAbsent(bucket, m);
            threadKeysPerPartner.computeIfAbsent(partnerId, k -> new HashSet<>()).add(tKey);
            if (m.getReceiver() != null
                    && myId.equals(m.getReceiver().getId())
                    && !Boolean.TRUE.equals(m.getIsRead())) {
                unreadPerThread.put(bucket, unreadPerThread.getOrDefault(bucket, 0L) + 1L);
            }
        }

        List<InboxDto> inbox = new ArrayList<>();
        for (Map.Entry<String, DirectMessage> entry : latestPerThread.entrySet()) {
            String bucket = entry.getKey();
            DirectMessage m = entry.getValue();
            Long partnerId = m.getSender().getId().equals(myId) ? m.getReceiver().getId() : m.getSender().getId();
            User partner = m.getSender().getId().equals(partnerId) ? m.getSender() : m.getReceiver();
            String msgThreadKey = ChatReplyHelper.normalizeDmThreadKey(mode, m.getThreadKey());

            boolean isGhostMode = "GHOST".equalsIgnoreCase(mode);
            boolean viewerKnowsPartnerReal = !isGhostMode
                    || ChatReplyHelper.isInitiatorViewingTarget(msgThreadKey, myId, partner.getId());

            String realName = (partner.getRealName() != null && !partner.getRealName().isBlank() && !partner.getRealName().equalsIgnoreCase("Student"))
                    ? partner.getRealName().trim()
                    : partner.getGhostName();
            String ghostName = (partner.getGhostName() != null && !partner.getGhostName().isBlank())
                    ? partner.getGhostName().trim()
                    : "Ghost";
            String profilePic = partner.getProfileImageUrl() != null ? partner.getProfileImageUrl() : "";

            boolean hasSplitGhostThreads = isGhostMode
                    && (threadKeysPerPartner.getOrDefault(partnerId, Collections.emptySet()).size() > 1
                            || msgThreadKey.startsWith("G2R_"));
            long unread = hasSplitGhostThreads
                    ? unreadPerThread.getOrDefault(bucket, 0L)
                    : dmRepository.countUnreadMessagesFromPartner(myId, partnerId, mode);

            boolean isLockedForMe = TimeCapsuleHelper.isLockedForViewer(
                    m.getUnlockAt(),
                    m.getSender() != null ? m.getSender().getId() : null,
                    myId,
                    Instant.now());
            String previewContent = isLockedForMe ? "\u23F3 Time Capsule" : m.getContent();
            String previewType = isLockedForMe ? TimeCapsuleHelper.CAPSULE_TYPE : m.getMessageType();

            // Privacy rule: in G2R where viewer initiated targeting partner's real profile,
            // return partner's Real Name as display label and NEVER send partner's Ghost Name.
            String outGhostField = isGhostMode
                    ? (viewerKnowsPartnerReal ? realName : ghostName)
                    : ghostName;
            String outRealField = isGhostMode
                    ? (viewerKnowsPartnerReal ? realName : ghostName)
                    : realName;

            inbox.add(new InboxDto(
                    partner.getId(),
                    outGhostField,
                    outRealField,
                    isGhostMode ? "" : profilePic,
                    partner.getPrimarySection() != null ? partner.getPrimarySection().getName() : "",
                    partner.getGender(),
                    previewContent,
                    previewType,
                    m.getCreatedAt(),
                    m.getChatMode(),
                    unread,
                    presenceService != null && presenceService.isUserOnline(partnerId),
                    m.getSender() != null && myId.equals(m.getSender().getId()),
                    msgThreadKey,
                    viewerKnowsPartnerReal
            ));
        }

        return ResponseEntity.ok(inbox);
    }

    public ResponseEntity<?> getHistory(Long userId, String mode) {
        return getHistory(userId, mode, null);
    }

    // GET /api/dm/{userId}?mode=DIRECT or ?mode=GHOST&threadKey=...
    @GetMapping("/{userId}")
    public ResponseEntity<?> getHistory(
            @PathVariable Long userId,
            @RequestParam(defaultValue = "DIRECT") String mode,
            @RequestParam(required = false) String threadKey) {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        String cleanThreadKey = ChatReplyHelper.resolveDmThreadKey(mode, threadKey, myId, userId);

        // Mark messages as read automatically upon opening history
        int marked = (threadKey != null && !threadKey.isBlank())
                ? dmRepository.markMessagesAsReadByThread(myId, userId, mode, cleanThreadKey)
                : dmRepository.markMessagesAsRead(myId, userId, mode);
        if (marked > 0) {
            broadcastDmReadReceipt(myId, userId, mode, cleanThreadKey);
        }

        List<DirectMessage> rawHistory = dmRepository.findChatHistoryByMode(myId, userId, mode);
        List<DirectMessage> history = rawHistory.stream()
                .filter(m -> cleanThreadKey.equals(ChatReplyHelper.normalizeDmThreadKey(m.getChatMode(), m.getThreadKey())))
                .toList();

        Map<Long, DirectMessage> historyById = new HashMap<>();
        for (DirectMessage dmItem : history) {
            if (dmItem.getId() != null) {
                historyById.put(dmItem.getId(), dmItem);
            }
        }

        boolean viewerKnowsPartnerReal = !"GHOST".equalsIgnoreCase(mode)
                || ChatReplyHelper.isInitiatorViewingTarget(cleanThreadKey, myId, userId);

        Instant now = Instant.now();
        List<ChatResponsePayload> payloads = history.stream().map(m -> {
            boolean isGhost = "GHOST".equalsIgnoreCase(m.getChatMode()) || "GHOST".equalsIgnoreCase(mode);
            String cleanMode = isGhost ? "GHOST" : "DIRECT";
            User sender = m.getSender();
            String displayName = ChatReplyHelper.resolveDmDisplayNameForViewer(sender, myId, cleanMode, cleanThreadKey);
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
                    .chatMode(cleanMode)
                    .threadKey(cleanThreadKey)
                    .partnerRealKnown(viewerKnowsPartnerReal);
            TimeCapsuleHelper.applyCapsuleToBuilder(
                    builder,
                    m.getUnlockAt(),
                    m.getCapsuleTitle(),
                    m.getContent(),
                    m.getMessageType(),
                    sender.getId(),
                    myId,
                    now);
            com.ghostcommunity.backend.service.ChatReplyHelper.applyDirectReplyToBuilder(
                    builder, m, isGhost, historyById, myId, cleanThreadKey);
            return builder.build();
        }).toList();

        return ResponseEntity.ok(payloads);
    }

    public ResponseEntity<?> sendMessage(
            Long userId,
            String mode,
            Map<String, String> request) {
        return sendMessage(userId, mode, null, request);
    }

    // POST /api/dm/{userId}?mode=DIRECT or ?mode=GHOST&threadKey=...
    @PostMapping("/{userId}")
    public ResponseEntity<?> sendMessage(
            @PathVariable Long userId,
            @RequestParam(defaultValue = "DIRECT") String mode,
            @RequestParam(required = false) String threadKey,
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
        String rawThreadKey = (threadKey != null && !threadKey.isBlank())
                ? threadKey
                : (request != null ? request.get("threadKey") : null);
        String cleanThreadKey = ChatReplyHelper.resolveDmThreadKey(cleanMode, rawThreadKey, sender.getId(), receiver.getId());

        Long requestedReplyId = com.ghostcommunity.backend.service.ChatReplyHelper.parseReplyId(request.get("replyToMessageId"));
        Optional<DirectMessage> replyTargetOpt = requestedReplyId != null ? dmRepository.findById(requestedReplyId) : Optional.empty();
        var resolvedReply = com.ghostcommunity.backend.service.ChatReplyHelper.resolveDirectReply(
                replyTargetOpt,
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
                .threadKey(cleanThreadKey)
                .replyToMessageId(resolvedReply.messageId())
                .replyToSender(resolvedReply.sender())
                .replyToPreview(resolvedReply.preview())
                .replyToType(resolvedReply.type())
                .unlockAt(unlockAt)
                .capsuleTitle(capsuleTitle)
                .capsuleUnlockedNotified(unlockAt != null ? Boolean.FALSE : null)
                .build();

        dmRepository.save(dm);

        Instant now = Instant.now();
        String secName = sender.getPrimarySection() != null ? sender.getPrimarySection().getName() : "";
        boolean isG2R = isGhost && cleanThreadKey.startsWith("G2R_");
        boolean senderKnowsReceiverReal = !isGhost || ChatReplyHelper.isInitiatorViewingTarget(cleanThreadKey, sender.getId(), receiver.getId());
        boolean receiverKnowsSenderReal = !isGhost || ChatReplyHelper.isInitiatorViewingTarget(cleanThreadKey, receiver.getId(), sender.getId());
        String senderNameForSender = ChatReplyHelper.resolveDmDisplayNameForViewer(sender, sender.getId(), cleanMode, cleanThreadKey);
        String senderNameForReceiver = ChatReplyHelper.resolveDmDisplayNameForViewer(sender, receiver.getId(), cleanMode, cleanThreadKey);

        Map<Long, DirectMessage> replyById = new HashMap<>();
        replyTargetOpt.ifPresent(orig -> {
            if (orig.getId() != null) replyById.put(orig.getId(), orig);
        });

        ChatResponsePayload senderPayload;
        if (dm.getUnlockAt() != null) {
            ChatResponsePayload.ChatResponsePayloadBuilder receiverBuilder = ChatResponsePayload.builder()
                    .messageId(dm.getId())
                    .senderId(sender.getId())
                    .ghostName(senderNameForReceiver)
                    .primarySection(secName)
                    .gender(sender.getGender())
                    .createdAt(dm.getCreatedAt())
                    .isSeen(false)
                    .chatMode(cleanMode)
                    .threadKey(cleanThreadKey)
                    .partnerRealKnown(receiverKnowsSenderReal)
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
            ChatReplyHelper.applyDirectReplyToBuilder(receiverBuilder, dm, isGhost, replyById, receiver.getId(), cleanThreadKey);
            ChatResponsePayload receiverPayload = receiverBuilder.build();

            ChatResponsePayload.ChatResponsePayloadBuilder senderBuilder = ChatResponsePayload.builder()
                    .messageId(dm.getId())
                    .senderId(sender.getId())
                    .ghostName(senderNameForSender)
                    .primarySection(secName)
                    .gender(sender.getGender())
                    .createdAt(dm.getCreatedAt())
                    .isSeen(false)
                    .isMe(true)
                    .chatMode(cleanMode)
                    .threadKey(cleanThreadKey)
                    .partnerRealKnown(senderKnowsReceiverReal)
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
            ChatReplyHelper.applyDirectReplyToBuilder(senderBuilder, dm, isGhost, replyById, sender.getId(), cleanThreadKey);
            senderPayload = senderBuilder.build();

            messagingTemplate.convertAndSend("/topic/user/" + receiver.getId(), receiverPayload);
            if (!sender.getId().equals(receiver.getId())) {
                messagingTemplate.convertAndSend("/topic/user/" + sender.getId(), senderPayload);
            }
        } else {
            ChatResponsePayload.ChatResponsePayloadBuilder receiverBuilder = ChatResponsePayload.builder()
                    .messageId(dm.getId())
                    .senderId(sender.getId())
                    .content(dm.getContent())
                    .messageType(dm.getMessageType())
                    .ghostName(senderNameForReceiver)
                    .primarySection(secName)
                    .gender(sender.getGender())
                    .createdAt(dm.getCreatedAt())
                    .isSeen(false)
                    .chatMode(cleanMode)
                    .threadKey(cleanThreadKey)
                    .partnerRealKnown(receiverKnowsSenderReal)
                    .replyToMessageId(dm.getReplyToMessageId())
                    .replyToSender(dm.getReplyToSender())
                    .replyToPreview(dm.getReplyToPreview())
                    .replyToType(dm.getReplyToType());
            ChatReplyHelper.applyDirectReplyToBuilder(receiverBuilder, dm, isGhost, replyById, receiver.getId(), cleanThreadKey);
            ChatResponsePayload receiverPayload = receiverBuilder.build();

            ChatResponsePayload.ChatResponsePayloadBuilder senderBuilder = ChatResponsePayload.builder()
                    .messageId(dm.getId())
                    .senderId(sender.getId())
                    .content(dm.getContent())
                    .messageType(dm.getMessageType())
                    .ghostName(senderNameForSender)
                    .primarySection(secName)
                    .gender(sender.getGender())
                    .createdAt(dm.getCreatedAt())
                    .isSeen(false)
                    .chatMode(cleanMode)
                    .threadKey(cleanThreadKey)
                    .partnerRealKnown(senderKnowsReceiverReal)
                    .replyToMessageId(dm.getReplyToMessageId())
                    .replyToSender(dm.getReplyToSender())
                    .replyToPreview(dm.getReplyToPreview())
                    .replyToType(dm.getReplyToType());
            ChatReplyHelper.applyDirectReplyToBuilder(senderBuilder, dm, isGhost, replyById, sender.getId(), cleanThreadKey);
            senderPayload = senderBuilder.build();

            messagingTemplate.convertAndSend("/topic/user/" + receiver.getId(), receiverPayload);
            if (!sender.getId().equals(receiver.getId())) {
                messagingTemplate.convertAndSend("/topic/user/" + sender.getId(), senderPayload);
            }
        }

        if (notificationService != null && !receiver.getId().equals(sender.getId())) {
            if (dm.getUnlockAt() != null) {
                if (isG2R) {
                    notificationService.notifyDirectCapsuleEvent(
                            sender.getId(),
                            receiver.getId(),
                            senderNameForReceiver,
                            cleanMode,
                            dm.getMessageType(),
                            dm.getCapsuleTitle(),
                            dm.getUnlockAt(),
                            false,
                            cleanThreadKey,
                            receiverKnowsSenderReal);
                } else {
                    notificationService.notifyDirectCapsuleEvent(
                            sender.getId(),
                            receiver.getId(),
                            senderNameForReceiver,
                            cleanMode,
                            dm.getMessageType(),
                            dm.getCapsuleTitle(),
                            dm.getUnlockAt(),
                            false);
                }
            } else {
                if (isG2R) {
                    notificationService.notifyDirectMessage(
                            sender.getId(),
                            receiver.getId(),
                            senderNameForReceiver,
                            cleanMode,
                            dm.getContent(),
                            dm.getMessageType(),
                            cleanThreadKey,
                            receiverKnowsSenderReal);
                } else {
                    notificationService.notifyDirectMessage(
                            sender.getId(),
                            receiver.getId(),
                            senderNameForReceiver,
                            cleanMode,
                            dm.getContent(),
                            dm.getMessageType());
                }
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
        String cleanMode = isGhost ? "GHOST" : "DIRECT";
        String msgThreadKey = ChatReplyHelper.normalizeDmThreadKey(cleanMode, dm.getThreadKey());
        User sender = dm.getSender();
        Long partnerId = sender.getId().equals(myId) ? dm.getReceiver().getId() : sender.getId();
        boolean viewerKnowsReal = !isGhost || ChatReplyHelper.isInitiatorViewingTarget(msgThreadKey, myId, partnerId);
        String displayName = ChatReplyHelper.resolveDmDisplayNameForViewer(sender, myId, cleanMode, msgThreadKey);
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
                .chatMode(cleanMode)
                .threadKey(msgThreadKey)
                .partnerRealKnown(viewerKnowsReal);
        TimeCapsuleHelper.applyCapsuleToBuilder(
                builder,
                dm.getUnlockAt(),
                dm.getCapsuleTitle(),
                dm.getContent(),
                dm.getMessageType(),
                sender.getId(),
                myId,
                now);
        com.ghostcommunity.backend.service.ChatReplyHelper.applyDirectReplyToBuilder(
                builder, dm, isGhost, Collections.emptyMap(), myId, msgThreadKey);
        return ResponseEntity.ok(builder.build());
    }

    public ResponseEntity<?> acceptReveal(Long userId) {
        return acceptReveal(userId, null);
    }

    // POST /api/dm/{userId}/accept-reveal?threadKey=...
    @PostMapping("/{userId}/accept-reveal")
    public ResponseEntity<?> acceptReveal(
            @PathVariable Long userId,
            @RequestParam(required = false) String threadKey) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User me = userRepository.findById(userDetails.getId()).orElseThrow();
        User partner = userRepository.findById(userId).orElseThrow();

        String originThreadKey = ChatReplyHelper.resolveDmThreadKey("GHOST", threadKey, me.getId(), partner.getId());

        // 1. Convert GHOST messages in this thread to DIRECT
        if (threadKey != null && !threadKey.isBlank()) {
            dmRepository.revealIdentitiesByThread(me.getId(), partner.getId(), originThreadKey);
        } else {
            dmRepository.revealIdentities(me.getId(), partner.getId());
        }

        // 2. Insert a SYSTEM message so both users see the milestone
        DirectMessage sysMsg = DirectMessage.builder()
                .sender(me)
                .receiver(partner)
                .content("Identities Revealed! " + me.getRealName() + " and " + partner.getRealName() + " can now see each other.")
                .messageType("SYSTEM")
                .chatMode("DIRECT")
                .threadKey("DIRECT")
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
                .threadKey("DIRECT")
                .originThreadKey(originThreadKey)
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

    public ResponseEntity<?> rejectReveal(Long userId) {
        return rejectReveal(userId, null);
    }

    // POST /api/dm/{userId}/reject-reveal?threadKey=...
    @PostMapping("/{userId}/reject-reveal")
    public ResponseEntity<?> rejectReveal(
            @PathVariable Long userId,
            @RequestParam(required = false) String threadKey) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User me = userRepository.findById(userDetails.getId()).orElseThrow();
        User partner = userRepository.findById(userId).orElseThrow();

        String cleanThreadKey = ChatReplyHelper.resolveDmThreadKey("GHOST", threadKey, me.getId(), partner.getId());

        // 1. Insert a SYSTEM message notifying that the reveal was declined so the REVEAL_REQUEST unread badge disappears
        DirectMessage sysMsg = DirectMessage.builder()
                .sender(me)
                .receiver(partner)
                .content("Identity reveal request was declined.")
                .messageType("SYSTEM")
                .chatMode("GHOST")
                .threadKey(cleanThreadKey)
                .build();
        dmRepository.save(sysMsg);

        // 2. Broadcast to WebSockets to force UI update for both users
        boolean partnerKnowsMyReal = ChatReplyHelper.isInitiatorViewingTarget(cleanThreadKey, partner.getId(), me.getId());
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
                .threadKey(cleanThreadKey)
                .build();

        messagingTemplate.convertAndSend("/topic/user/" + partner.getId(), payload);
        messagingTemplate.convertAndSend("/topic/user/" + me.getId(), payload);

        if (notificationService != null && !me.getId().equals(partner.getId())) {
            String declinerLabel = ChatReplyHelper.resolveDmDisplayNameForViewer(me, partner.getId(), "GHOST", cleanThreadKey);
            if (cleanThreadKey.startsWith("G2R_")) {
                notificationService.notifyIdentityRevealDeclined(me.getId(), partner.getId(), declinerLabel, cleanThreadKey, partnerKnowsMyReal);
            } else {
                notificationService.notifyIdentityRevealDeclined(me.getId(), partner.getId(), declinerLabel);
            }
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
            String deleteThreadKey = ChatReplyHelper.normalizeDmThreadKey(deleteMode, m.getThreadKey());
            String deleteJson = "{\"action\":\"DELETE\",\"messageId\":" + messageId + ",\"chatMode\":\"" + deleteMode + "\",\"threadKey\":\"" + deleteThreadKey + "\"}";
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

    public ResponseEntity<?> clearChat(Long partnerId, String mode) {
        return clearChat(partnerId, mode, null);
    }

    // DELETE /api/dm/{partnerId}/clear?mode=DIRECT|GHOST&threadKey=...
    @DeleteMapping("/{partnerId}/clear")
    public ResponseEntity<?> clearChat(
            @PathVariable Long partnerId,
            @RequestParam(defaultValue = "DIRECT") String mode,
            @RequestParam(required = false) String threadKey) {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        Long myId = userDetails.getId();

        String cleanThreadKey = ChatReplyHelper.resolveDmThreadKey(mode, threadKey, myId, partnerId);
        List<DirectMessage> messages = (threadKey != null && !threadKey.isBlank())
                ? dmRepository.findAllMessagesBetweenUsersByThread(myId, partnerId, mode, cleanThreadKey)
                : dmRepository.findAllMessagesBetweenUsers(myId, partnerId, mode);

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

        String cleanMode = "GHOST".equalsIgnoreCase(dm.getChatMode()) ? "GHOST" : "DIRECT";
        String msgThreadKey = ChatReplyHelper.normalizeDmThreadKey(cleanMode, dm.getThreadKey());
        Map<String, Long> emojiCounts = aggregateEmojiCounts(userReactions);
        Map<String, Object> payload = new HashMap<>();
        payload.put("action", "REACTION");
        payload.put("messageId", dm.getId());
        payload.put("reactions", emojiCounts);
        payload.put("chatMode", cleanMode);
        payload.put("threadKey", msgThreadKey);

        Long partnerId = isSender ? dm.getReceiver().getId() : dm.getSender().getId();
        messagingTemplate.convertAndSend("/topic/user/" + user.getId(), (Object) payload);
        messagingTemplate.convertAndSend("/topic/user/" + partnerId, (Object) payload);

        if (notificationService != null && addedOrUpdated && !isSender) {
            boolean isGhost = "GHOST".equals(cleanMode);
            Long authorId = dm.getSender().getId();
            boolean authorKnowsReactorReal = !isGhost
                    || ChatReplyHelper.isInitiatorViewingTarget(msgThreadKey, authorId, user.getId());
            String reactorName = ChatReplyHelper.resolveDmDisplayNameForViewer(user, authorId, cleanMode, msgThreadKey);

            boolean isLockedCapsule = TimeCapsuleHelper.isLockedForAll(dm.getUnlockAt(), Instant.now());
            if (isGhost && msgThreadKey.startsWith("G2R_")) {
                notificationService.notifyMessageReaction(
                        cleanMode,
                        authorId,
                        user.getId(),
                        reactorName,
                        emoji,
                        isLockedCapsule ? null : dm.getContent(),
                        isLockedCapsule ? TimeCapsuleHelper.CAPSULE_TYPE : dm.getMessageType(),
                        user.getId(),
                        null,
                        msgThreadKey,
                        authorKnowsReactorReal);
            } else {
                notificationService.notifyMessageReaction(
                        cleanMode,
                        authorId,
                        user.getId(),
                        reactorName,
                        emoji,
                        isLockedCapsule ? null : dm.getContent(),
                        isLockedCapsule ? TimeCapsuleHelper.CAPSULE_TYPE : dm.getMessageType(),
                        user.getId(),
                        null);
            }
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
