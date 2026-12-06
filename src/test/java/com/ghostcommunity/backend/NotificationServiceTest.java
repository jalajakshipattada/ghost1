package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.NotificationController;
import com.ghostcommunity.backend.model.AppNotification;
import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.repository.AppNotificationRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class NotificationServiceTest {

    @Mock
    private AppNotificationRepository notificationRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private Authentication authentication;

    @Mock
    private SecurityContext securityContext;

    @InjectMocks
    private NotificationService notificationService;

    @InjectMocks
    private NotificationController notificationController;

    private College college;
    private Section cse;
    private Section ece;
    private User alice;
    private User bob;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        college = College.builder().id(1L).name("ATME College").build();
        cse = Section.builder().id(10L).name("CSE").college(college).build();
        ece = Section.builder().id(20L).name("ECE").college(college).build();

        alice = User.builder()
                .id(101L)
                .email("alice@test.edu")
                .realName("Alice Real")
                .ghostName("PhantomFox")
                .college(college)
                .primarySection(cse)
                .status(UserStatus.ACTIVE)
                .build();

        bob = User.builder()
                .id(102L)
                .email("bob@test.edu")
                .realName("Bob Real")
                .ghostName("ShadowOwl")
                .college(college)
                .primarySection(ece)
                .status(UserStatus.ACTIVE)
                .build();

        when(securityContext.getAuthentication()).thenReturn(authentication);
        SecurityContextHolder.setContext(securityContext);
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyPostLike_savesAndEmitsStomp_andIgnoresSelfLike() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));

        // Self-like should do nothing
        notificationService.notifyPostLike(55L, 101L, 101L, "PhantomFox", "Hello");
        verify(notificationRepository, never()).saveAll(any());

        // Bob likes Alice's post
        notificationService.notifyPostLike(55L, 101L, 102L, "ShadowOwl", "[DIRECT|Alice Real] First test post!");

        ArgumentCaptor<List<AppNotification>> cap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository).saveAll(cap.capture());
        assertEquals(1, cap.getValue().size());
        AppNotification saved = cap.getValue().get(0);
        assertEquals("LIKE", saved.getType());
        assertEquals("ShadowOwl liked your post", saved.getTitle());
        assertEquals("First test post!", saved.getBody());
        assertEquals("55", saved.getTargetId());

        verify(messagingTemplate).convertAndSend(eq("/topic/user/101/notifications"), ArgumentMatchers.<Object>any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyRallySectionPoints_notifiesAllBranchesInCollege() {
        when(userRepository.findAllActiveInCollege(1L)).thenReturn(List.of(alice, bob));

        notificationService.notifyRallySectionPoints(1L, "CSE", 3, 2, "PhantomFox", 18);

        ArgumentCaptor<List<AppNotification>> cap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository).saveAll(cap.capture());
        assertEquals(2, cap.getValue().size());

        AppNotification first = cap.getValue().get(0);
        assertEquals("RALLY_POINTS", first.getType());
        assertTrue(first.getTitle().contains("CSE earned 3 points!"));
        assertTrue(first.getBody().contains("finished #2"));

        verify(messagingTemplate).convertAndSend(eq("/topic/user/101/notifications"), ArgumentMatchers.<Object>any());
        verify(messagingTemplate).convertAndSend(eq("/topic/user/102/notifications"), ArgumentMatchers.<Object>any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyDirectMessage_ghostModeUsesGhostNameOnly() {
        when(userRepository.findById(102L)).thenReturn(Optional.of(bob));

        notificationService.notifyDirectMessage(101L, 102L, "PhantomFox", "GHOST", "Meet at library", "TEXT");

        ArgumentCaptor<List<AppNotification>> cap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository).saveAll(cap.capture());
        AppNotification saved = cap.getValue().get(0);

        assertEquals("GHOST_CHAT", saved.getType());
        assertEquals("GHOST", saved.getChatMode());
        assertTrue(saved.getTitle().contains("PhantomFox"));
        assertFalse(saved.getTitle().contains("Alice Real"));
        assertEquals("Meet at library", saved.getBody());
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifySectionAndAllCollegeChats_notifyCorrectRecipients() {
        when(userRepository.findActiveSectionRecipients(10L, 101L)).thenReturn(List.of(bob));
        notificationService.notifySectionChatMessage(10L, "CSE", 101L, "PhantomFox", "", "IMAGE");

        ArgumentCaptor<List<AppNotification>> secCap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(1)).saveAll(secCap.capture());
        assertEquals("SECTION_CHAT", secCap.getValue().get(0).getType());
        assertTrue(secCap.getValue().get(0).getTitle().contains("#CSE"));
        assertTrue(secCap.getValue().get(0).getBody().contains("Sent an image"));

        when(userRepository.findActiveCollegeRecipients(1L, 101L)).thenReturn(List.of(bob));
        notificationService.notifyAllCollegeChatMessage(1L, 101L, "PhantomFox", "CSE", "Exam postponed!", "TEXT");

        ArgumentCaptor<List<AppNotification>> colCap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(2)).saveAll(colCap.capture());
        assertEquals("COLLEGE_CHAT", colCap.getValue().get(0).getType());
        assertEquals("Exam postponed!", colCap.getValue().get(0).getBody());
    }

    @Test
    void notificationController_registersTokenAndReturnsList() {
        UserDetailsImpl details = new UserDetailsImpl(101L, "alice@test.edu", "pwd", UserStatus.ACTIVE, 1L, List.of());
        when(authentication.getPrincipal()).thenReturn(details);
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));

        ResponseEntity<?> regResp = notificationController.registerFcmToken(Map.of("token", "fcm_abc_123"));
        assertEquals(HttpStatus.OK, regResp.getStatusCode());
        assertEquals("fcm_abc_123", alice.getFcmToken());
        verify(userRepository).save(alice);

        AppNotification item = AppNotification.builder()
                .id(1L)
                .recipient(alice)
                .type("LIKE")
                .title("ShadowOwl liked your post")
                .body("Cool photo!")
                .targetId("55")
                .isRead(false)
                .createdAt(LocalDateTime.now())
                .build();
        when(notificationRepository.findByRecipientIdOrderByCreatedAtDesc(eq(101L), any(PageRequest.class)))
                .thenReturn(List.of(item));
        when(notificationRepository.countByRecipientIdAndIsReadFalse(101L)).thenReturn(1L);

        ResponseEntity<?> listResp = notificationController.getMyNotifications(50);
        assertEquals(HttpStatus.OK, listResp.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) listResp.getBody();
        assertNotNull(body);
        assertEquals(1L, body.get("unreadCount"));
    }
}
