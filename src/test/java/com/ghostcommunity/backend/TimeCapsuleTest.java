package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.DirectMessageController;
import com.ghostcommunity.backend.controller.MessageController;
import com.ghostcommunity.backend.controller.ReactionController;
import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.DirectMessage;
import com.ghostcommunity.backend.model.Message;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.repository.DirectMessageRepository;
import com.ghostcommunity.backend.repository.MessageReactionRepository;
import com.ghostcommunity.backend.repository.MessageRepository;
import com.ghostcommunity.backend.repository.SectionReadRepository;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.CapsuleUnlockScheduler;
import com.ghostcommunity.backend.service.NotificationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TimeCapsuleTest {

    @Mock private MessageRepository messageRepository;
    @Mock private DirectMessageRepository dmRepository;
    @Mock private UserRepository userRepository;
    @Mock private SectionRepository sectionRepository;
    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private SectionReadRepository sectionReadRepository;
    @Mock private MessageReactionRepository messageReactionRepository;
    @Mock private NotificationService notificationService;

    @InjectMocks private MessageController messageController;
    @InjectMocks private DirectMessageController directMessageController;
    @InjectMocks private ReactionController reactionController;
    @InjectMocks private CapsuleUnlockScheduler capsuleUnlockScheduler;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(User user) {
        UserDetailsImpl principal = UserDetailsImpl.build(user);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
    }

    private User makeUser(Long id, String realName, String ghostName, College college, Section section) {
        return User.builder()
                .id(id)
                .email("user" + id + "@college.edu")
                .realName(realName)
                .ghostName(ghostName)
                .passwordHash("hash")
                .status(UserStatus.ACTIVE)
                .college(college)
                .primarySection(section)
                .build();
    }

    @Test
    void communityCapsuleShowsImmediatelyToSenderMasksBroadcastAndNeverLeaksRealName() {
        College college = College.builder().id(1L).name("Canara").build();
        Section section = Section.builder().id(10L).name("CSE-2").college(college).build();
        User sender = makeUser(11L, "Chirag Real Secret", "GhostRider", college, section);
        User receiver = makeUser(12L, "Riya Real", "NeonFox", college, section);

        ReflectionTestUtils.setField(messageController, "notificationService", notificationService);
        authenticateAs(sender);

        when(userRepository.findByIdWithSectionAndCollege(11L)).thenReturn(Optional.of(sender));
        when(sectionRepository.findById(10L)).thenReturn(Optional.of(section));
        when(messageRepository.save(any(Message.class))).thenAnswer(inv -> {
            Message m = inv.getArgument(0);
            m.setId(500L);
            if (m.getCreatedAt() == null) m.setCreatedAt(LocalDateTime.now());
            return m;
        });

        String futureIso = Instant.now().plusSeconds(3600).toString();
        ResponseEntity<?> res = messageController.sendMessageToSection(10L, Map.of(
                "content", "https://pub-test.r2.dev/media/secret.mp4",
                "messageType", "VIDEO",
                "unlockAt", futureIso,
                "capsuleTitle", "Open after finals"
        ));

        assertEquals(200, res.getStatusCode().value());
        ChatResponsePayload senderBody = assertInstanceOf(ChatResponsePayload.class, res.getBody());
        assertEquals(Boolean.TRUE, senderBody.getIsCapsule());
        assertEquals(Boolean.FALSE, senderBody.getIsLocked());
        assertEquals(Boolean.TRUE, senderBody.getCapsuleLockedForOthers());
        assertEquals("VIDEO", senderBody.getMessageType());
        assertEquals("https://pub-test.r2.dev/media/secret.mp4", senderBody.getContent());
        assertEquals("GhostRider", senderBody.getGhostName());

        ArgumentCaptor<ChatResponsePayload> wsCaptor = ArgumentCaptor.forClass(ChatResponsePayload.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/section/10"), wsCaptor.capture());
        ChatResponsePayload wsPayload = wsCaptor.getValue();
        assertEquals(Boolean.TRUE, wsPayload.getIsLocked());
        assertEquals("CAPSULE", wsPayload.getMessageType());
        assertEquals("VIDEO", wsPayload.getCapsuleMediaType());
        assertEquals("", wsPayload.getContent());
        assertEquals("GhostRider", wsPayload.getGhostName());

        verify(notificationService).notifySectionCapsuleEvent(
                eq(1L), eq(10L), eq("CSE-2"), eq(11L), eq("GhostRider"),
                eq("VIDEO"), eq("Open after finals"), any(Instant.class), eq(false));

        // Receiver history & reveal before unlockAt must mask content and never leak realName
        authenticateAs(receiver);
        Message saved = Message.builder()
                .id(500L)
                .author(sender)
                .college(college)
                .destinationSection(section)
                .content("https://pub-test.r2.dev/media/secret.mp4")
                .messageType("VIDEO")
                .unlockAt(Instant.parse(futureIso))
                .capsuleTitle("Open after finals")
                .createdAt(LocalDateTime.now())
                .build();
        when(userRepository.findById(12L)).thenReturn(Optional.of(receiver));
        when(messageRepository.findByDestinationSectionIdOrderByCreatedAtAsc(10L)).thenReturn(List.of(saved));
        when(messageReactionRepository.countReactionsBySectionId(10L)).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        List<ChatResponsePayload> hist = (List<ChatResponsePayload>) messageController.getSectionHistory(10L).getBody();
        assertNotNull(hist);
        assertEquals(1, hist.size());
        assertEquals(Boolean.TRUE, hist.get(0).getIsLocked());
        assertEquals("", hist.get(0).getContent());
        assertEquals("GhostRider", hist.get(0).getGhostName());

        when(userRepository.findByIdWithSectionAndCollege(12L)).thenReturn(Optional.of(receiver));
        when(messageRepository.findById(500L)).thenReturn(Optional.of(saved));
        ResponseEntity<?> earlyReveal = messageController.revealSectionCapsule(500L);
        assertEquals(425, earlyReveal.getStatusCode().value());
    }

    @Test
    void ghostDmAndDirectDmRespectIdentityPrivacyAndMaskLockedReactions() {
        College college = College.builder().id(1L).name("Canara").build();
        Section section = Section.builder().id(10L).name("CSE-2").college(college).build();
        User sender = makeUser(21L, "Chirag Real", "ShadowOne", college, section);
        User receiver = makeUser(22L, "Ananya Real", "SilverMoon", college, section);

        ReflectionTestUtils.setField(directMessageController, "notificationService", notificationService);
        authenticateAs(sender);
        when(userRepository.findById(21L)).thenReturn(Optional.of(sender));
        when(userRepository.findById(22L)).thenReturn(Optional.of(receiver));
        when(dmRepository.save(any(DirectMessage.class))).thenAnswer(inv -> {
            DirectMessage dm = inv.getArgument(0);
            if (dm.getId() == null) dm.setId(700L);
            if (dm.getCreatedAt() == null) dm.setCreatedAt(LocalDateTime.now());
            return dm;
        });

        String futureIso = Instant.now().plusSeconds(3600).toString();
        ResponseEntity<?> ghostRes = directMessageController.sendMessage(22L, "GHOST", Map.of(
                "content", "Secret ghost voice note",
                "messageType", "AUDIO",
                "unlockAt", futureIso,
                "capsuleTitle", "Midnight note"
        ));
        assertEquals(200, ghostRes.getStatusCode().value());

        ChatResponsePayload senderView = assertInstanceOf(ChatResponsePayload.class, ghostRes.getBody());
        assertEquals(Boolean.FALSE, senderView.getIsLocked());
        assertEquals("Secret ghost voice note", senderView.getContent());
        assertEquals("ShadowOne", senderView.getGhostName());

        ArgumentCaptor<ChatResponsePayload> partnerWs = ArgumentCaptor.forClass(ChatResponsePayload.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/user/22"), partnerWs.capture());
        assertEquals(Boolean.TRUE, partnerWs.getValue().getIsLocked());
        assertEquals("", partnerWs.getValue().getContent());
        assertEquals("ShadowOne", partnerWs.getValue().getGhostName());

        verify(notificationService).notifyDirectCapsuleEvent(
                eq(21L), eq(22L), eq("ShadowOne"), eq("GHOST"),
                eq("AUDIO"), eq("Midnight note"), any(Instant.class), eq(false));

        // Direct DM uses Real Name cleanly
        ResponseEntity<?> directRes = directMessageController.sendMessage(22L, "DIRECT", Map.of(
                "content", "Direct secret text",
                "messageType", "TEXT",
                "unlockAt", futureIso
        ));
        assertEquals(200, directRes.getStatusCode().value());
        verify(notificationService).notifyDirectCapsuleEvent(
                eq(21L), eq(22L), eq("Chirag Real"), eq("DIRECT"),
                eq("TEXT"), isNull(), any(Instant.class), eq(false));

        // Receiver reacts while Ghost capsule is locked -> notification uses Ghost Name & masked preview
        authenticateAs(receiver);
        DirectMessage lockedDm = DirectMessage.builder()
                .id(700L)
                .sender(sender)
                .receiver(receiver)
                .content("Secret ghost voice note")
                .messageType("AUDIO")
                .chatMode("GHOST")
                .unlockAt(Instant.parse(futureIso))
                .build();
        when(dmRepository.findById(700L)).thenReturn(Optional.of(lockedDm));
        ResponseEntity<?> reactRes = directMessageController.reactToMessage(700L, Map.of("emoji", "❤️"));
        assertEquals(200, reactRes.getStatusCode().value());
        verify(notificationService).notifyMessageReaction(
                eq("GHOST"), eq(21L), eq(22L), eq("SilverMoon"),
                eq("❤️"), isNull(), eq("CAPSULE"), eq(22L), isNull());
    }

    @Test
    void communityReactionAndSchedulerUnlockNeverLeakRealNames() {
        College college = College.builder().id(1L).name("Canara").build();
        Section section = Section.builder().id(10L).name("CSE-2").college(college).build();
        User sender = makeUser(31L, "Chirag Real", "GhostRider", college, section);
        User reactor = makeUser(32L, "Vikram Real", "CyberWolf", college, section);

        ReflectionTestUtils.setField(reactionController, "notificationService", notificationService);
        ReflectionTestUtils.setField(capsuleUnlockScheduler, "notificationService", notificationService);

        Message lockedMsg = Message.builder()
                .id(800L)
                .author(sender)
                .college(college)
                .destinationSection(section)
                .content("Secret community text")
                .messageType("TEXT")
                .unlockAt(Instant.now().plusSeconds(1200))
                .capsuleTitle("Surprise")
                .capsuleUnlockedNotified(false)
                .createdAt(LocalDateTime.now())
                .build();

        authenticateAs(reactor);
        when(userRepository.findById(32L)).thenReturn(Optional.of(reactor));
        when(messageRepository.findById(800L)).thenReturn(Optional.of(lockedMsg));
        when(messageReactionRepository.findByMessageIdAndUserId(800L, 32L)).thenReturn(Optional.empty());
        when(messageReactionRepository.countReactionsByEmoji(800L)).thenReturn(List.of());

        reactionController.toggleReaction(800L, Map.of("emoji", "🔥"));
        verify(notificationService).notifyMessageReaction(
                eq("COMMUNITY"), eq(31L), eq(32L), eq("CyberWolf"),
                eq("🔥"), isNull(), eq("CAPSULE"), eq(10L), eq("CSE-2"));

        // Now simulate unlock time arrived -> scheduler unlocks & notifies all with Ghost Name
        Message dueCommunity = Message.builder()
                .id(801L)
                .author(sender)
                .college(college)
                .destinationSection(section)
                .content("Unlocked community text!")
                .messageType("TEXT")
                .unlockAt(Instant.now().minusSeconds(5))
                .capsuleTitle("Finals")
                .capsuleUnlockedNotified(false)
                .createdAt(LocalDateTime.now())
                .build();
        when(messageRepository.findDueCapsules(any(Instant.class))).thenReturn(List.of(dueCommunity));
        when(dmRepository.findDueDmCapsules(any(Instant.class))).thenReturn(List.of());

        capsuleUnlockScheduler.processDueCapsules();

        assertEquals(Boolean.TRUE, dueCommunity.getCapsuleUnlockedNotified());
        ArgumentCaptor<ChatResponsePayload> unlockCaptor = ArgumentCaptor.forClass(ChatResponsePayload.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/section/10"), unlockCaptor.capture());
        assertEquals("CAPSULE_UNLOCK", unlockCaptor.getValue().getAction());
        assertEquals(Boolean.FALSE, unlockCaptor.getValue().getIsLocked());
        assertEquals("Unlocked community text!", unlockCaptor.getValue().getContent());
        assertEquals("GhostRider", unlockCaptor.getValue().getGhostName());

        verify(notificationService).notifySectionCapsuleEvent(
                eq(1L), eq(10L), eq("CSE-2"), eq(31L), eq("GhostRider"),
                eq("TEXT"), eq("Finals"), any(Instant.class), eq(true));
    }
}
