package com.ghostcommunity.backend.service;

import com.ghostcommunity.backend.model.DirectMessage;
import com.ghostcommunity.backend.model.Message;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.repository.DirectMessageRepository;
import com.ghostcommunity.backend.repository.MessageReactionRepository;
import com.ghostcommunity.backend.repository.MessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Periodically unlocks Time Capsules whose unlockAt UTC timestamp has arrived,
 * broadcasts live CAPSULE_UNLOCK updates over STOMP, and delivers unlock notifications.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CapsuleUnlockScheduler {

    private final MessageRepository messageRepository;
    private final DirectMessageRepository dmRepository;
    private final MessageReactionRepository messageReactionRepository;
    private final SimpMessagingTemplate messagingTemplate;

    @Autowired(required = false)
    private NotificationService notificationService;

    @Scheduled(fixedDelay = 15000)
    @Transactional
    public void processDueCapsules() {
        Instant now = Instant.now();
        unlockCommunityCapsules(now);
        unlockDirectCapsules(now);
    }

    public void unlockCommunityCapsules(Instant now) {
        List<Message> dueMessages = messageRepository.findDueCapsules(now);
        if (dueMessages == null || dueMessages.isEmpty()) {
            return;
        }
        for (Message m : dueMessages) {
            try {
                m.setCapsuleUnlockedNotified(true);
                messageRepository.save(m);

                User author = m.getAuthor();
                if (author == null) continue;
                String ghost = ChatReplyHelper.resolveSectionSenderName(author);
                boolean isAuthorAdmin = author.isAdmin();
                String secName = isAuthorAdmin
                        ? "System"
                        : (author.getPrimarySection() != null ? author.getPrimarySection().getName() : "");

                Map<String, Long> reactions = Collections.emptyMap();
                try {
                    List<Object[]> rows = messageReactionRepository.countReactionsByEmoji(m.getId());
                    if (rows != null && !rows.isEmpty()) {
                        Map<String, Long> rMap = new HashMap<>();
                        for (Object[] row : rows) {
                            rMap.put((String) row[0], ((Number) row[1]).longValue());
                        }
                        reactions = rMap;
                    }
                } catch (Exception ignored) {}

                ChatResponsePayload.ChatResponsePayloadBuilder builder = ChatResponsePayload.builder()
                        .action("CAPSULE_UNLOCK")
                        .messageId(m.getId())
                        .senderId(author.getId())
                        .ghostName(ghost)
                        .primarySection(secName)
                        .gender(isAuthorAdmin ? null : author.getGender())
                        .isAdmin(isAuthorAdmin)
                        .createdAt(m.getCreatedAt())
                        .reactions(reactions)
                        .isForwarded(Boolean.TRUE.equals(m.getIsForwarded()));
                TimeCapsuleHelper.applyCapsuleToBuilder(
                        builder,
                        m.getUnlockAt(),
                        m.getCapsuleTitle(),
                        m.getContent(),
                        m.getMessageType(),
                        author.getId(),
                        null,
                        now);
                ChatResponsePayload payload = builder.build();

                if (m.getDestinationSection() != null) {
                    messagingTemplate.convertAndSend("/topic/section/" + m.getDestinationSection().getId(), payload);
                    if (notificationService != null) {
                        notificationService.notifySectionCapsuleEvent(
                                m.getCollege() != null ? m.getCollege().getId() : null,
                                m.getDestinationSection().getId(),
                                m.getDestinationSection().getName(),
                                author.getId(),
                                ghost,
                                m.getMessageType(),
                                m.getCapsuleTitle(),
                                m.getUnlockAt(),
                                true);
                    }
                }
            } catch (Exception e) {
                log.warn("Failed to unlock community capsule {}: {}", m.getId(), e.getMessage());
            }
        }
    }

    public void unlockDirectCapsules(Instant now) {
        List<DirectMessage> dueDms = dmRepository.findDueDmCapsules(now);
        if (dueDms == null || dueDms.isEmpty()) {
            return;
        }
        for (DirectMessage dm : dueDms) {
            try {
                dm.setCapsuleUnlockedNotified(true);
                dmRepository.save(dm);

                User sender = dm.getSender();
                User receiver = dm.getReceiver();
                if (sender == null || receiver == null) continue;

                boolean isGhost = "GHOST".equalsIgnoreCase(dm.getChatMode());
                String cleanMode = isGhost ? "GHOST" : "DIRECT";
                String threadKey = ChatReplyHelper.normalizeDmThreadKey(cleanMode, dm.getThreadKey());
                boolean receiverKnowsReal = !isGhost
                        || ChatReplyHelper.isInitiatorViewingTarget(threadKey, receiver.getId(), sender.getId());
                String receiverDisplayName = ChatReplyHelper.resolveDmDisplayNameForViewer(sender, receiver.getId(), cleanMode, threadKey);
                String senderDisplayName = ChatReplyHelper.resolveDmDisplayNameForViewer(sender, sender.getId(), cleanMode, threadKey);

                ChatResponsePayload.ChatResponsePayloadBuilder receiverBuilder = ChatResponsePayload.builder()
                        .action("CAPSULE_UNLOCK")
                        .messageId(dm.getId())
                        .senderId(sender.getId())
                        .ghostName(receiverDisplayName)
                        .primarySection(sender.getPrimarySection() != null ? sender.getPrimarySection().getName() : "")
                        .gender(sender.getGender())
                        .createdAt(dm.getCreatedAt())
                        .isSeen(Boolean.TRUE.equals(dm.getIsRead()))
                        .chatMode(cleanMode)
                        .threadKey(threadKey)
                        .partnerRealKnown(receiverKnowsReal);
                TimeCapsuleHelper.applyCapsuleToBuilder(
                        receiverBuilder,
                        dm.getUnlockAt(),
                        dm.getCapsuleTitle(),
                        dm.getContent(),
                        dm.getMessageType(),
                        sender.getId(),
                        null,
                        now);
                ChatResponsePayload receiverPayload = receiverBuilder.build();
                messagingTemplate.convertAndSend("/topic/user/" + receiver.getId(), receiverPayload);

                if (!sender.getId().equals(receiver.getId())) {
                    boolean senderKnowsReal = !isGhost
                            || ChatReplyHelper.isInitiatorViewingTarget(threadKey, sender.getId(), receiver.getId());
                    ChatResponsePayload.ChatResponsePayloadBuilder senderBuilder = ChatResponsePayload.builder()
                            .action("CAPSULE_UNLOCK")
                            .messageId(dm.getId())
                            .senderId(sender.getId())
                            .ghostName(senderDisplayName)
                            .primarySection(sender.getPrimarySection() != null ? sender.getPrimarySection().getName() : "")
                            .gender(sender.getGender())
                            .createdAt(dm.getCreatedAt())
                            .isSeen(Boolean.TRUE.equals(dm.getIsRead()))
                            .isMe(true)
                            .chatMode(cleanMode)
                            .threadKey(threadKey)
                            .partnerRealKnown(senderKnowsReal);
                    TimeCapsuleHelper.applyCapsuleToBuilder(
                            senderBuilder,
                            dm.getUnlockAt(),
                            dm.getCapsuleTitle(),
                            dm.getContent(),
                            dm.getMessageType(),
                            sender.getId(),
                            sender.getId(),
                            now);
                    messagingTemplate.convertAndSend("/topic/user/" + sender.getId(), senderBuilder.build());
                }

                if (notificationService != null && !sender.getId().equals(receiver.getId())) {
                    if (isGhost && threadKey.startsWith("G2R_")) {
                        notificationService.notifyDirectCapsuleEvent(
                                sender.getId(),
                                receiver.getId(),
                                receiverDisplayName,
                                cleanMode,
                                dm.getMessageType(),
                                dm.getCapsuleTitle(),
                                dm.getUnlockAt(),
                                true,
                                threadKey,
                                receiverKnowsReal);
                    } else {
                        notificationService.notifyDirectCapsuleEvent(
                                sender.getId(),
                                receiver.getId(),
                                receiverDisplayName,
                                cleanMode,
                                dm.getMessageType(),
                                dm.getCapsuleTitle(),
                                dm.getUnlockAt(),
                                true);
                    }
                }
            } catch (Exception e) {
                log.warn("Failed to unlock DM capsule {}: {}", dm.getId(), e.getMessage());
            }
        }
    }
}
