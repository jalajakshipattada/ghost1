package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.MessageController;
import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.Message;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.repository.*;
import com.ghostcommunity.backend.security.UserDetailsImpl;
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

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ForwardedMessageTest {

    @Mock private MessageRepository messageRepository;
    @Mock private UserRepository userRepository;
    @Mock private SectionRepository sectionRepository;
    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private SectionReadRepository sectionReadRepository;
    @Mock private MessageReactionRepository messageReactionRepository;

    @InjectMocks
    private MessageController messageController;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void sendForwardedMediaMessagePersistsAndBroadcastsForwardedFlagWithForwarderGhostName() {
        College college = College.builder().id(1L).name("Canara").build();
        Section sourceSection = Section.builder().id(5L).name("CSE-A").college(college).build();
        Section targetSection = Section.builder().id(6L).name("CSE-B").college(college).build();
        User forwarder = User.builder()
                .id(42L)
                .email("forwarder@college.edu")
                .realName("Chirag Real")
                .ghostName("NightOwl")
                .passwordHash("hash")
                .status(UserStatus.ACTIVE)
                .college(college)
                .primarySection(sourceSection)
                .build();

        UserDetailsImpl principal = UserDetailsImpl.build(forwarder);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);

        when(userRepository.findByIdWithSectionAndCollege(42L)).thenReturn(Optional.of(forwarder));
        when(sectionRepository.findById(6L)).thenReturn(Optional.of(targetSection));
        when(messageRepository.save(any(Message.class))).thenAnswer(inv -> {
            Message m = inv.getArgument(0);
            m.setId(901L);
            if (m.getCreatedAt() == null) m.setCreatedAt(LocalDateTime.now());
            return m;
        });

        ResponseEntity<?> res = messageController.sendMessageToSection(
                6L,
                Map.of(
                        "content", "https://pub-test.r2.dev/media/clip.mp4\nCheck this",
                        "messageType", "VIDEO",
                        "isForwarded", true
                )
        );
        assertEquals(200, res.getStatusCode().value());

        ArgumentCaptor<Message> savedCaptor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(savedCaptor.capture());
        assertEquals(Boolean.TRUE, savedCaptor.getValue().getIsForwarded());
        assertEquals("VIDEO", savedCaptor.getValue().getMessageType());

        ChatResponsePayload body = assertInstanceOf(ChatResponsePayload.class, res.getBody());
        assertEquals(Boolean.TRUE, body.getIsForwarded());
        assertEquals("NightOwl", body.getGhostName());
        verify(messagingTemplate).convertAndSend(eq("/topic/section/6"), eq(body));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sectionHistoryIncludesForwardedFlagAndDefaultsOldMessagesToFalse() {
        College college = College.builder().id(1L).name("Canara").build();
        Section section = Section.builder().id(6L).name("CSE-B").college(college).build();
        User viewer = User.builder()
                .id(42L)
                .email("viewer@college.edu")
                .realName("Viewer")
                .ghostName("NightOwl")
                .passwordHash("hash")
                .status(UserStatus.ACTIVE)
                .college(college)
                .primarySection(section)
                .build();

        UserDetailsImpl principal = UserDetailsImpl.build(viewer);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);

        Message normalMsg = Message.builder()
                .id(1L)
                .author(viewer)
                .college(college)
                .destinationSection(section)
                .content("Regular audio note")
                .messageType("AUDIO")
                .isForwarded(null)
                .createdAt(LocalDateTime.now().minusMinutes(2))
                .build();
        Message forwardedMsg = Message.builder()
                .id(2L)
                .author(viewer)
                .college(college)
                .destinationSection(section)
                .content("https://pub-test.r2.dev/media/voice.m4a")
                .messageType("AUDIO")
                .isForwarded(true)
                .createdAt(LocalDateTime.now().minusMinutes(1))
                .build();

        when(userRepository.findById(42L)).thenReturn(Optional.of(viewer));
        when(messageRepository.findByDestinationSectionIdOrderByCreatedAtAsc(6L))
                .thenReturn(List.of(normalMsg, forwardedMsg));
        when(messageReactionRepository.countReactionsBySectionId(6L))
                .thenReturn(Collections.emptyList());

        ResponseEntity<?> res = messageController.getSectionHistory(6L);
        assertEquals(200, res.getStatusCode().value());
        List<ChatResponsePayload> history = (List<ChatResponsePayload>) res.getBody();
        assertNotNull(history);
        assertEquals(2, history.size());
        assertEquals(Boolean.FALSE, history.get(0).getIsForwarded());
        assertEquals(Boolean.TRUE, history.get(1).getIsForwarded());
    }
}
