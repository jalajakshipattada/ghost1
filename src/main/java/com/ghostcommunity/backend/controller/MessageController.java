package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.Message;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.payload.MessageResponse;
import com.ghostcommunity.backend.repository.MessageReactionRepository;
import com.ghostcommunity.backend.repository.MessageRepository;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.TimeCapsuleHelper;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/messages")
@RequiredArgsConstructor
public class MessageController {

    private final MessageRepository messageRepository;
    private final UserRepository userRepository;
    private final SectionRepository sectionRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private final com.ghostcommunity.backend.repository.SectionReadRepository sectionReadRepository;
    private final MessageReactionRepository messageReactionRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.service.NotificationService notificationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.repository.ReportRepository reportRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.repository.WeirdStoryRepository weirdStoryRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.repository.WeirdStoryPartRepository weirdStoryPartRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.repository.BlockRepository blockRepository;

    /**
     * POST /api/messages/section/{sectionId}
     * Universal endpoint to send messages / post shares directly to a section.
     */
    @PostMapping("/section/{sectionId}")
    public ResponseEntity<?> sendMessageToSection(
            @PathVariable Long sectionId,
            @RequestBody java.util.Map<String, Object> request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User author = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElseThrow();
        Section destinationSection = sectionRepository.findById(sectionId).orElseThrow();

        if (!destinationSection.getCollege().getId().equals(author.getCollege().getId())) {
            return ResponseEntity.status(403).body(new MessageResponse("Security Violation"));
        }

        String content = extractString(request, "content");
        if (content == null || content.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(new MessageResponse("Content cannot be empty"));
        }
        String rawType = extractString(request, "messageType");
        String messageType = (rawType != null && !rawType.trim().isEmpty()) ? rawType : "TEXT";
        boolean isForwarded = parseBooleanFlag(request != null ? request.get("isForwarded") : null);
        Instant unlockAt;
        String capsuleTitle;
        try {
            unlockAt = TimeCapsuleHelper.parseAndValidateUnlockAt(extractString(request, "unlockAt"));
            capsuleTitle = TimeCapsuleHelper.sanitizeTitle(extractString(request, "capsuleTitle"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(new MessageResponse(e.getMessage()));
        }
        Long requestedReplyId = com.ghostcommunity.backend.service.ChatReplyHelper.parseReplyId(extractString(request, "replyToMessageId"));
        var resolvedReply = com.ghostcommunity.backend.service.ChatReplyHelper.resolveSectionReply(
                requestedReplyId != null ? messageRepository.findById(requestedReplyId) : java.util.Optional.empty(),
                author.getCollege() != null ? author.getCollege().getId() : null,
                sectionId,
                requestedReplyId,
                extractString(request, "replyToSender"),
                extractString(request, "replyToPreview"),
                extractString(request, "replyToType")
        );

        Message message = Message.builder()
                .author(author)
                .college(author.getCollege())
                .destinationSection(destinationSection)
                .content(content)
                .messageType(messageType)
                .replyToMessageId(resolvedReply.messageId())
                .replyToSender(resolvedReply.sender())
                .replyToPreview(resolvedReply.preview())
                .replyToType(resolvedReply.type())
                .isForwarded(isForwarded)
                .unlockAt(unlockAt)
                .capsuleTitle(capsuleTitle)
                .capsuleUnlockedNotified(unlockAt != null ? Boolean.FALSE : null)
                .build();

        message = messageRepository.save(message);

        // Advance sender's read count so sender never sees own message as unread
        try {
            Long messageId = message.getId();
            long newTotal = messageRepository.countByDestinationSectionId(sectionId);
            var readOpt = sectionReadRepository.findByUserIdAndSectionId(author.getId(), sectionId);
            var sr = readOpt.orElseGet(() -> com.ghostcommunity.backend.model.SectionRead.builder().user(author).section(destinationSection).build());
            sr.setLastReadMessageId(messageId);
            sr.setLastReadCount(newTotal);
            sectionReadRepository.save(sr);
        } catch (Exception ignored) {}

        // Add war points for activity
        author.setWarPoints(author.getWarPoints() + 10);
        userRepository.save(author);

        boolean isCapsule = message.getUnlockAt() != null;
        String broadcastGhost = com.ghostcommunity.backend.service.ChatReplyHelper.resolveSectionSenderName(author);
        if (!isCapsule && ("POST_SHARE".equals(message.getMessageType()) || (message.getContent() != null && message.getContent().contains("[POST_SHARE]")))) {
            if (message.getContent() != null && message.getContent().contains("\"sharedByName\":\"")) {
                int s = message.getContent().indexOf("\"sharedByName\":\"") + 16;
                int e = message.getContent().indexOf("\"", s);
                if (e != -1) {
                    String n = message.getContent().substring(s, e).trim();
                    if (!n.isBlank() && !n.equalsIgnoreCase("Student") && !n.contains("ADMIN")) {
                        broadcastGhost = n;
                    }
                }
            } else if (message.getContent() != null && message.getContent().contains("\"sharedByDirect\":true")) {
                String rName = author.getRealName();
                if (rName != null && !rName.isBlank() && !rName.equalsIgnoreCase("Student")) {
                    broadcastGhost = rName;
                } else if (author.getEmail() != null && author.getEmail().contains("@")) {
                    String prefix = author.getEmail().split("@")[0];
                    if (!prefix.isBlank()) {
                        broadcastGhost = Character.toUpperCase(prefix.charAt(0)) + prefix.substring(1).toLowerCase();
                    }
                } else {
                    broadcastGhost = "Member";
                }
            }
        }

        Instant now = Instant.now();
        String secName = author.getPrimarySection() != null ? author.getPrimarySection().getName() : "";

        ChatResponsePayload response;
        if (isCapsule) {
            // Shared WebSocket broadcast MUST stay locked for non-senders if unlockAt is in the future
            ChatResponsePayload.ChatResponsePayloadBuilder wsBuilder = ChatResponsePayload.builder()
                    .messageId(message.getId())
                    .senderId(author.getId())
                    .ghostName(broadcastGhost)
                    .primarySection(secName)
                    .gender(author.getGender())
                    .createdAt(message.getCreatedAt())
                    .isSeen(false)
                    .replyToMessageId(message.getReplyToMessageId())
                    .replyToSender(message.getReplyToSender())
                    .replyToPreview(message.getReplyToPreview())
                    .replyToType(message.getReplyToType())
                    .isForwarded(Boolean.TRUE.equals(message.getIsForwarded()));
            TimeCapsuleHelper.applyCapsuleToBuilder(
                    wsBuilder,
                    message.getUnlockAt(),
                    message.getCapsuleTitle(),
                    message.getContent(),
                    message.getMessageType(),
                    author.getId(),
                    null,
                    now);
            messagingTemplate.convertAndSend("/topic/section/" + sectionId, wsBuilder.build());

            // HTTP response goes ONLY to the authenticated sender, who can view their own capsule immediately
            ChatResponsePayload.ChatResponsePayloadBuilder senderBuilder = ChatResponsePayload.builder()
                    .messageId(message.getId())
                    .senderId(author.getId())
                    .ghostName(broadcastGhost)
                    .primarySection(secName)
                    .gender(author.getGender())
                    .createdAt(message.getCreatedAt())
                    .isSeen(false)
                    .isMe(true)
                    .replyToMessageId(message.getReplyToMessageId())
                    .replyToSender(message.getReplyToSender())
                    .replyToPreview(message.getReplyToPreview())
                    .replyToType(message.getReplyToType())
                    .isForwarded(Boolean.TRUE.equals(message.getIsForwarded()));
            TimeCapsuleHelper.applyCapsuleToBuilder(
                    senderBuilder,
                    message.getUnlockAt(),
                    message.getCapsuleTitle(),
                    message.getContent(),
                    message.getMessageType(),
                    author.getId(),
                    author.getId(),
                    now);
            response = senderBuilder.build();
        } else {
            response = ChatResponsePayload.builder()
                    .messageId(message.getId())
                    .senderId(author.getId())
                    .content(message.getContent())
                    .messageType(message.getMessageType())
                    .ghostName(broadcastGhost)
                    .primarySection(secName)
                    .gender(author.getGender())
                    .createdAt(message.getCreatedAt())
                    .isSeen(false)
                    .replyToMessageId(message.getReplyToMessageId())
                    .replyToSender(message.getReplyToSender())
                    .replyToPreview(message.getReplyToPreview())
                    .replyToType(message.getReplyToType())
                    .isForwarded(Boolean.TRUE.equals(message.getIsForwarded()))
                    .build();
            messagingTemplate.convertAndSend("/topic/section/" + sectionId, response);
        }

        if (notificationService != null) {
            if (isCapsule) {
                notificationService.notifySectionCapsuleEvent(
                        destinationSection.getCollege() != null ? destinationSection.getCollege().getId() : null,
                        destinationSection.getId(),
                        destinationSection.getName(),
                        author.getId(),
                        broadcastGhost,
                        message.getMessageType(),
                        message.getCapsuleTitle(),
                        message.getUnlockAt(),
                        false);
            } else {
                notificationService.notifySectionChatMessage(
                        destinationSection.getCollege() != null ? destinationSection.getCollege().getId() : null,
                        destinationSection.getId(),
                        destinationSection.getName(),
                        author.getId(),
                        broadcastGhost,
                        message.getContent(),
                        message.getMessageType());
            }
        }

        return ResponseEntity.ok(response);
    }

    /**
     * GET /api/messages/section/{sectionId}/history
     * Returns the last 50 messages for a section so the chat screen can
     * pre-populate history when the user opens the room.
     */
    @GetMapping("/section/{sectionId}/history")
    public ResponseEntity<?> getSectionHistory(@PathVariable Long sectionId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User currentUser = userRepository.findById(userDetails.getId()).orElseThrow();

        List<Message> messages = messageRepository.findByDestinationSectionIdOrderByCreatedAtAsc(sectionId);

        List<Object[]> reactionCounts = messageReactionRepository.countReactionsBySectionId(sectionId);
        Map<Long, Map<String, Long>> reactionMap = new HashMap<>();
        for (Object[] row : reactionCounts) {
            Long msgId = (Long) row[0];
            String emoji = (String) row[1];
            Long count = ((Number) row[2]).longValue();
            reactionMap.computeIfAbsent(msgId, k -> new HashMap<>()).put(emoji, count);
        }

        Long maxOthers = sectionReadRepository.findMaxLastReadMessageIdByOthers(sectionId, currentUser.getId());
        Map<Long, Message> messagesById = new HashMap<>();
        for (Message msg : messages) {
            if (msg.getId() != null) {
                messagesById.put(msg.getId(), msg);
            }
        }

        java.util.Set<Long> blockedIds = Collections.emptySet();
        if (blockRepository != null && currentUser.getId() != null) {
            try {
                List<Long> rawBlocked = blockRepository.findBlockedIdsByBlockerId(currentUser.getId());
                if (rawBlocked != null && !rawBlocked.isEmpty()) {
                    blockedIds = new java.util.HashSet<>(rawBlocked);
                }
            } catch (Exception ignored) {}
        }
        final java.util.Set<Long> finalBlockedIds = blockedIds;

        List<ChatResponsePayload> history = messages.stream()
                .filter(m -> m.getAuthor() != null
                        && (m.getAuthor().getId() == null || !finalBlockedIds.contains(m.getAuthor().getId())))
                .map(m -> {
                    boolean isAuthorAdmin = m.getAuthor().isAdmin();
                    String secName = isAuthorAdmin
                            ? "System"
                            : ((m.getAuthor().getPrimarySection() != null)
                                    ? m.getAuthor().getPrimarySection().getName()
                                    : "");
                    String ghost = isAuthorAdmin
                            ? "Campus Admin"
                            : ((m.getAuthor().getGhostName() != null && !m.getAuthor().getGhostName().isBlank())
                                    ? m.getAuthor().getGhostName()
                                    : "Ghost");
                    if ("POST_SHARE".equals(m.getMessageType()) || (m.getContent() != null && m.getContent().contains("[POST_SHARE]"))) {
                        // For post shares, NEVER force "⚠️ ADMIN" or "Student" as sharer name!
                        String extractedSharer = null;
                        if (m.getContent() != null && m.getContent().contains("\"sharedByName\":\"")) {
                            int s = m.getContent().indexOf("\"sharedByName\":\"") + 16;
                            int e = m.getContent().indexOf("\"", s);
                            if (e != -1) {
                                String n = m.getContent().substring(s, e).trim();
                                if (!n.isBlank() && !n.equalsIgnoreCase("Student") && !n.contains("ADMIN")) {
                                    extractedSharer = n;
                                }
                            }
                        }
                        if (extractedSharer != null) {
                            ghost = extractedSharer;
                        } else if (m.getContent() != null && m.getContent().contains("\"sharedByDirect\":true")) {
                            String rName = m.getAuthor().getRealName();
                            if (rName != null && !rName.isBlank() && !rName.equalsIgnoreCase("Student")) {
                                ghost = rName;
                            } else if (m.getAuthor().getEmail() != null && m.getAuthor().getEmail().contains("@")) {
                                String prefix = m.getAuthor().getEmail().split("@")[0];
                                if (!prefix.isBlank()) {
                                    ghost = Character.toUpperCase(prefix.charAt(0)) + prefix.substring(1).toLowerCase();
                                }
                            } else {
                                ghost = "Member";
                            }
                        } else {
                            ghost = (m.getAuthor().getGhostName() != null && !m.getAuthor().getGhostName().isBlank())
                                    ? m.getAuthor().getGhostName() : (isAuthorAdmin ? "Campus Admin" : "Ghost");
                        }
                    }
                    boolean isMeMsg = m.getAuthor().getId().equals(currentUser.getId());
                    ChatResponsePayload.ChatResponsePayloadBuilder builder = ChatResponsePayload.builder()
                            .messageId(m.getId())
                            .senderId(m.getAuthor().getId())
                            .ghostName(ghost)
                            .primarySection(secName)
                            .gender(isAuthorAdmin ? null : m.getAuthor().getGender())
                            .isAdmin(isAuthorAdmin)
                            .createdAt(m.getCreatedAt())
                            .reactions(reactionMap.getOrDefault(m.getId(), Collections.emptyMap()))
                            .isSeen(isMeMsg && maxOthers != null && maxOthers >= m.getId())
                            .isMe(isMeMsg)
                            .isForwarded(Boolean.TRUE.equals(m.getIsForwarded()));
                    TimeCapsuleHelper.applyCapsuleToBuilder(
                            builder,
                            m.getUnlockAt(),
                            m.getCapsuleTitle(),
                            m.getContent(),
                            m.getMessageType(),
                            m.getAuthor().getId(),
                            currentUser.getId(),
                            Instant.now());
                    com.ghostcommunity.backend.service.ChatReplyHelper.applySectionReplyToBuilder(builder, m, messagesById);
                    return builder.build();
                })
                .toList();

        // Mark section read when entering room to view history
        try {
            Long maxId = messageRepository.findMaxIdByDestinationSectionId(sectionId);
            long total = messageRepository.countByDestinationSectionId(sectionId);
            var readOpt = sectionReadRepository.findByUserIdAndSectionId(currentUser.getId(), sectionId);
            Section sec = sectionRepository.findById(sectionId).orElse(null);
            if (sec != null) {
                var sr = readOpt.orElseGet(() -> com.ghostcommunity.backend.model.SectionRead.builder().user(currentUser).section(sec).build());
                sr.setLastReadMessageId(maxId != null ? maxId : 0L);
                sr.setLastReadCount(total);
                sectionReadRepository.save(sr);

                // Broadcast live read event to section so senders' ticks turn pink-blue mix immediately
                if (maxId != null && maxId > 0) {
                    Map<String, Object> readEvent = new HashMap<>();
                    readEvent.put("action", "READ");
                    readEvent.put("sectionId", sectionId);
                    readEvent.put("lastReadMessageId", maxId);
                    readEvent.put("readerId", currentUser.getId());
                    readEvent.put("readerGhostName", currentUser.getGhostName());
                    messagingTemplate.convertAndSend("/topic/section/" + sectionId, (Object) readEvent);
                }
            }
        } catch (Exception ignored) {}

        return ResponseEntity.ok(history);
    }

    @PostMapping("/section/{sectionId}/read")
    public ResponseEntity<?> markSectionRead(@PathVariable Long sectionId) {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof UserDetailsImpl userDetails) {
                User user = userRepository.findById(userDetails.getId()).orElse(null);
                if (user != null) {
                    Long maxId = messageRepository.findMaxIdByDestinationSectionId(sectionId);
                    long total = messageRepository.countByDestinationSectionId(sectionId);
                    var readOpt = sectionReadRepository.findByUserIdAndSectionId(user.getId(), sectionId);
                    Section sec = sectionRepository.findById(sectionId).orElse(null);
                    if (sec != null) {
                        var sr = readOpt.orElseGet(() -> com.ghostcommunity.backend.model.SectionRead.builder().user(user).section(sec).build());
                        sr.setLastReadMessageId(maxId != null ? maxId : 0L);
                        sr.setLastReadCount(total);
                        sectionReadRepository.save(sr);

                        if (maxId != null && maxId > 0) {
                            Map<String, Object> readEvent = new HashMap<>();
                            readEvent.put("action", "READ");
                            readEvent.put("sectionId", sectionId);
                            readEvent.put("lastReadMessageId", maxId);
                            readEvent.put("readerId", user.getId());
                            readEvent.put("readerGhostName", user.getGhostName());
                            messagingTemplate.convertAndSend("/topic/section/" + sectionId, (Object) readEvent);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return ResponseEntity.ok("READ");
    }

    /**
     * Returns Ghost-only viewer list for a message in a section (excluding message sender).
     * Never exposes real names or personal profile photos in Community chats.
     */
    @GetMapping("/section/{sectionId}/seen/{messageId}")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ResponseEntity<?> getMessageSeenBy(
            @PathVariable Long sectionId,
            @PathVariable Long messageId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User currentUser = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElseThrow();
        Section section = sectionRepository.findById(sectionId).orElseThrow();

        if (!section.getCollege().getId().equals(currentUser.getCollege().getId())) {
            return ResponseEntity.status(403).body(new MessageResponse("Forbidden"));
        }

        Message target = messageRepository.findById(messageId).orElse(null);
        if (target == null || target.getDestinationSection() == null
                || !target.getDestinationSection().getId().equals(sectionId)) {
            return ResponseEntity.notFound().build();
        }

        Long senderId = target.getAuthor() != null ? target.getAuthor().getId() : currentUser.getId();
        List<com.ghostcommunity.backend.model.SectionRead> reads =
                sectionReadRepository.findViewersForMessage(sectionId, senderId, messageId);

        List<Map<String, Object>> viewers = new java.util.ArrayList<>();
        if (reads != null) {
            for (com.ghostcommunity.backend.model.SectionRead sr : reads) {
                User reader = sr.getUser();
                if (reader == null) continue;
                boolean readerAdmin = reader.isAdmin();
                Map<String, Object> entry = new java.util.LinkedHashMap<>();
                entry.put("ghostName", com.ghostcommunity.backend.service.ChatReplyHelper.resolveSectionSenderName(reader));
                entry.put("primarySection", readerAdmin
                        ? "System"
                        : (reader.getPrimarySection() != null ? reader.getPrimarySection().getName() : ""));
                entry.put("gender", readerAdmin ? null : reader.getGender());
                entry.put("seenAt", sr.getUpdatedAt());
                viewers.add(entry);
            }
        }

        return ResponseEntity.ok(Map.of(
                "messageId", messageId,
                "seenCount", viewers.size(),
                "viewers", viewers
        ));
    }

    /**
     * GET /api/messages/capsule/{messageId}/reveal
     * Releases a Community Time Capsule once server UTC time >= unlockAt (or immediately for the sender).
     * Never exposes real names.
     */
    @GetMapping("/capsule/{messageId}/reveal")
    public ResponseEntity<?> revealSectionCapsule(@PathVariable Long messageId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User currentUser = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElseThrow();
        Message m = messageRepository.findById(messageId).orElse(null);
        if (m == null || m.getAuthor() == null) {
            return ResponseEntity.notFound().build();
        }
        if (m.getCollege() == null || currentUser.getCollege() == null
                || !m.getCollege().getId().equals(currentUser.getCollege().getId())) {
            return ResponseEntity.status(403).body(new MessageResponse("Forbidden"));
        }

        Instant now = Instant.now();
        if (TimeCapsuleHelper.isLockedForViewer(m.getUnlockAt(), m.getAuthor().getId(), currentUser.getId(), now)) {
            return ResponseEntity.status(425).body(Map.of(
                    "locked", true,
                    "unlockAt", m.getUnlockAt().toString(),
                    "serverTime", now.toString()
            ));
        }

        boolean isAuthorAdmin = m.getAuthor().isAdmin();
        String secName = isAuthorAdmin
                ? "System"
                : (m.getAuthor().getPrimarySection() != null ? m.getAuthor().getPrimarySection().getName() : "");
        String ghost = com.ghostcommunity.backend.service.ChatReplyHelper.resolveSectionSenderName(m.getAuthor());

        ChatResponsePayload.ChatResponsePayloadBuilder builder = ChatResponsePayload.builder()
                .action("CAPSULE_UNLOCK")
                .messageId(m.getId())
                .senderId(m.getAuthor().getId())
                .ghostName(ghost)
                .primarySection(secName)
                .gender(isAuthorAdmin ? null : m.getAuthor().getGender())
                .isAdmin(isAuthorAdmin)
                .createdAt(m.getCreatedAt())
                .isMe(m.getAuthor().getId().equals(currentUser.getId()))
                .isForwarded(Boolean.TRUE.equals(m.getIsForwarded()));
        TimeCapsuleHelper.applyCapsuleToBuilder(
                builder,
                m.getUnlockAt(),
                m.getCapsuleTitle(),
                m.getContent(),
                m.getMessageType(),
                m.getAuthor().getId(),
                currentUser.getId(),
                now);
        com.ghostcommunity.backend.service.ChatReplyHelper.applySectionReplyToBuilder(builder, m, Collections.emptyMap());
        return ResponseEntity.ok(builder.build());
    }

    @DeleteMapping("/{messageId}")
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<?> deleteMessage(@PathVariable Long messageId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User currentUser = userRepository.findById(userDetails.getId()).orElseThrow();

        Message message = messageRepository.findById(messageId)
                .orElseThrow(() -> new RuntimeException("Message not found"));

        // 1. Strict Security: You can only delete your own message! (Unless you are an Admin)
        if (!message.getAuthor().getId().equals(currentUser.getId()) && !currentUser.isAdmin()) {
            return ResponseEntity.status(403).body(new MessageResponse("Error: You can only delete your own messages."));
        }

        // 2. If it's Media (Image/Video), delete the actual file from the server's hard drive!
        if ("IMAGE".equals(message.getMessageType()) || "VIDEO".equals(message.getMessageType())) {
            try {
                String[] parts = message.getContent().split("/");
                String fileName = parts[parts.length - 1];
                java.nio.file.Path filePath = java.nio.file.Paths.get("uploads").resolve(fileName).normalize();
                java.nio.file.Files.deleteIfExists(filePath);
            } catch (Exception e) {
                System.out.println("Could not delete media file: " + e.getMessage());
            }
        }

        // 3. Clean up foreign-key references (reactions, reports, weird stories) before deleting the message
        if (messageReactionRepository != null) {
            messageReactionRepository.deleteByMessageId(messageId);
        }
        if (reportRepository != null) {
            reportRepository.detachReportsForMessage(messageId);
        }
        if (weirdStoryRepository != null) {
            weirdStoryRepository.findByMessageId(messageId).ifPresent(story -> {
                if (weirdStoryPartRepository != null) {
                    weirdStoryPartRepository.deleteByStoryId(story.getId());
                }
                weirdStoryRepository.delete(story);
            });
        }

        // 4. Delete it permanently from the database
        messageRepository.delete(message);

        // 4. Broadcast a "DELETE" event to the live WebSocket!
        String topic = message.getDestinationSection() != null
                ? "/topic/section/" + message.getDestinationSection().getId()
                : "/topic/college/" + message.getCollege().getId();

        messagingTemplate.convertAndSend(topic, "{\"action\": \"DELETE\", \"messageId\": " + messageId + "}");

        return ResponseEntity.ok(new MessageResponse("Message deleted successfully."));
    }

    // DEBUG ENDPOINT (Restricted to Admins Only)
    @GetMapping("/simulate/{sectionId}")
    public ResponseEntity<?> simulateIncomingMessage(@PathVariable Long sectionId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof UserDetailsImpl userDetails)) {
            return ResponseEntity.status(401).body(new MessageResponse("Unauthorized"));
        }
        User author = userRepository.findByIdWithSectionAndCollege(userDetails.getId())
                .orElseThrow(() -> new RuntimeException("User not found"));
        if (!author.isAdmin()) {
            return ResponseEntity.status(403).body(new MessageResponse("Forbidden: Admin access required."));
        }
        
        Section section = author.getCollege().getSections().stream()
                .filter(s -> s.getId().equals(sectionId))
                .findFirst()
                .orElse(author.getPrimarySection()); // Fallback to their own section

        Message fakeMessage = Message.builder()
                .author(author)
                .college(author.getCollege())
                .destinationSection(section)
                .content("Hello! This is a test message to trigger the green dot!")
                .messageType("TEXT")
                .build();
        
        messageRepository.save(fakeMessage);
        return ResponseEntity.ok(new MessageResponse("Simulated message inserted. Watch your phone!"));
    }

    private static String extractString(Map<String, Object> map, String key) {
        if (map == null) return null;
        Object val = map.get(key);
        return val != null ? val.toString() : null;
    }

    private static boolean parseBooleanFlag(Object val) {
        if (val instanceof Boolean b) return b;
        return val != null && "true".equalsIgnoreCase(val.toString().trim());
    }
}


