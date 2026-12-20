package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.Message;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.SectionRead;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.payload.ChatMessagePayload;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.repository.MessageRepository;
import com.ghostcommunity.backend.repository.SectionReadRepository;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.ChatReplyHelper;
import com.ghostcommunity.backend.service.TimeCapsuleHelper;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;

@Slf4j
@Controller
@RequiredArgsConstructor
public class ChatController {

    private final SimpMessagingTemplate messagingTemplate;
    private final UserRepository userRepository;
    private final SectionRepository sectionRepository;
    private final MessageRepository messageRepository;
    private final SectionReadRepository sectionReadRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ghostcommunity.backend.service.NotificationService notificationService;

    // Mobile app sends message to: /app/chat.section.1
    @MessageMapping("/chat.section.{sectionId}")
    public void sendMessageToSection(@DestinationVariable Long sectionId, @Payload ChatMessagePayload chatMessage, Authentication authentication) {
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User author = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElseThrow();
        Section destinationSection = sectionRepository.findById(sectionId).orElseThrow();

        // SECURITY CHECK: You can only chat in rooms that belong to your College!
        if (!destinationSection.getCollege().getId().equals(author.getCollege().getId())) {
            throw new RuntimeException("Security Violation: You cannot chat in another college's room.");
        }

        ChatReplyHelper.ResolvedReply resolvedReply = ChatReplyHelper.resolveSectionReply(
                chatMessage.getReplyToMessageId() != null
                        ? messageRepository.findById(chatMessage.getReplyToMessageId())
                        : java.util.Optional.empty(),
                author.getCollege() != null ? author.getCollege().getId() : null,
                sectionId,
                chatMessage.getReplyToMessageId(),
                chatMessage.getReplyToSender(),
                chatMessage.getReplyToPreview(),
                chatMessage.getReplyToType()
        );

        Instant unlockAt = null;
        String capsuleTitle = null;
        if (chatMessage.getUnlockAt() != null && !chatMessage.getUnlockAt().isBlank()) {
            try {
                unlockAt = TimeCapsuleHelper.parseAndValidateUnlockAt(chatMessage.getUnlockAt());
                capsuleTitle = TimeCapsuleHelper.sanitizeTitle(chatMessage.getCapsuleTitle());
            } catch (IllegalArgumentException e) {
                throw new RuntimeException(e.getMessage());
            }
        }

        // 1. Save to Database securely
        Message message = Message.builder()
                .author(author)
                .college(author.getCollege())
                .destinationSection(destinationSection)
                .content(chatMessage.getContent())
                .messageType(chatMessage.getMessageType())
                .replyToMessageId(resolvedReply.messageId())
                .replyToSender(resolvedReply.sender())
                .replyToPreview(resolvedReply.preview())
                .replyToType(resolvedReply.type())
                .isForwarded(Boolean.TRUE.equals(chatMessage.getIsForwarded()))
                .unlockAt(unlockAt)
                .capsuleTitle(capsuleTitle)
                .capsuleUnlockedNotified(unlockAt != null ? Boolean.FALSE : null)
                .build();
        
        message = messageRepository.save(message);

        // Advance sender's read pointer so sender never sees own message as unread
        try {
            Long messageId = message.getId();
            long total = messageRepository.countByDestinationSectionId(sectionId);
            var readOpt = sectionReadRepository.findByUserIdAndSectionId(author.getId(), sectionId);
            SectionRead sr = readOpt.orElseGet(() -> SectionRead.builder().user(author).section(destinationSection).build());
            sr.setLastReadMessageId(messageId);
            sr.setLastReadCount(total);
            sectionReadRepository.save(sr);
        } catch (Exception e) {
            log.error("Failed to update sender's SectionRead: {}", e.getMessage());
        }

        // RULE: Per each msg add 10 points to a particular user (used to attack)
        author.setWarPoints(author.getWarPoints() + 10);
        userRepository.save(author);

        // Track section message count
        try {
            destinationSection.setMessageCount(destinationSection.getMessageCount() + 1);
            sectionRepository.save(destinationSection);
        } catch (Exception e) {
            log.error("Failed to advance section message count: {}", e.getMessage());
        }

        String ghostName = ChatReplyHelper.resolveSectionSenderName(author);
        Instant now = Instant.now();

        // 2. Build the PUBLIC response (Strips Real Name & masks locked capsules for shared broadcast)
        ChatResponsePayload.ChatResponsePayloadBuilder builder = ChatResponsePayload.builder()
                .messageId(message.getId())
                .senderId(author.getId())
                .ghostName(ghostName)
                .primarySection(author.getPrimarySection() != null ? author.getPrimarySection().getName() : "")
                .gender(author.getGender())
                .createdAt(message.getCreatedAt())
                .isSeen(false)
                .replyToMessageId(message.getReplyToMessageId())
                .replyToSender(message.getReplyToSender())
                .replyToPreview(message.getReplyToPreview())
                .replyToType(message.getReplyToType())
                .isForwarded(Boolean.TRUE.equals(message.getIsForwarded()));
        TimeCapsuleHelper.applyCapsuleToBuilder(
                builder,
                message.getUnlockAt(),
                message.getCapsuleTitle(),
                message.getContent(),
                message.getMessageType(),
                author.getId(),
                null,
                now);
        ChatResponsePayload response = builder.build();

        // 3. Broadcast out to all students currently looking at this section's chat room
        messagingTemplate.convertAndSend("/topic/section/" + sectionId, response);

        if (notificationService != null) {
            if (message.getUnlockAt() != null) {
                notificationService.notifySectionCapsuleEvent(
                        destinationSection.getCollege() != null ? destinationSection.getCollege().getId() : null,
                        destinationSection.getId(),
                        destinationSection.getName(),
                        author.getId(),
                        ghostName,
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
                        ghostName,
                        message.getContent(),
                        message.getMessageType());
            }
        }
    }

    // Mobile app sends message to: /app/chat.allcollege
    @MessageMapping("/chat.allcollege")
    public void sendMessageToAllCollege(@Payload ChatMessagePayload chatMessage, Authentication authentication) {
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User author = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElseThrow();

        ChatReplyHelper.ResolvedReply resolvedReply = ChatReplyHelper.resolveSectionReply(
                chatMessage.getReplyToMessageId() != null
                        ? messageRepository.findById(chatMessage.getReplyToMessageId())
                        : java.util.Optional.empty(),
                author.getCollege() != null ? author.getCollege().getId() : null,
                null,
                chatMessage.getReplyToMessageId(),
                chatMessage.getReplyToSender(),
                chatMessage.getReplyToPreview(),
                chatMessage.getReplyToType()
        );

        // Null destinationSection indicates an "All College" broadcast
        Message message = Message.builder()
                .author(author)
                .college(author.getCollege())
                .destinationSection(null) 
                .content(chatMessage.getContent())
                .messageType(chatMessage.getMessageType())
                .replyToMessageId(resolvedReply.messageId())
                .replyToSender(resolvedReply.sender())
                .replyToPreview(resolvedReply.preview())
                .replyToType(resolvedReply.type())
                .isForwarded(Boolean.TRUE.equals(chatMessage.getIsForwarded()))
                .build();
        
        message = messageRepository.save(message);

        // Rule: +10 War Points to author
        author.setWarPoints(author.getWarPoints() + 10);
        userRepository.save(author);

        // Track primary section message count
        try {
            if (author.getPrimarySection() != null) {
                Section primSec = author.getPrimarySection();
                primSec.setMessageCount(primSec.getMessageCount() + 1);
                sectionRepository.save(primSec);
            }
        } catch (Exception e) {
            log.error("Failed to advance allcollege message count: {}", e.getMessage());
        }

        ChatResponsePayload response = ChatResponsePayload.builder()
                .messageId(message.getId())
                .senderId(author.getId())
                .content(message.getContent())
                .messageType(message.getMessageType())
                .ghostName(author.getGhostName())
                .primarySection(author.getPrimarySection().getName())
                .gender(author.getGender())
                .createdAt(message.getCreatedAt())
                .replyToMessageId(message.getReplyToMessageId())
                .replyToSender(message.getReplyToSender())
                .replyToPreview(message.getReplyToPreview())
                .replyToType(message.getReplyToType())
                .isForwarded(Boolean.TRUE.equals(message.getIsForwarded()))
                .build();

        // Broadcast to everyone in the author's college
        messagingTemplate.convertAndSend("/topic/college/" + author.getCollege().getId(), response);

        if (notificationService != null && author.getCollege() != null) {
            notificationService.notifyAllCollegeChatMessage(
                    author.getCollege().getId(),
                    author.getId(),
                    author.getGhostName(),
                    author.getPrimarySection() != null ? author.getPrimarySection().getName() : "",
                    message.getContent(),
                    message.getMessageType());
        }
    }
}
