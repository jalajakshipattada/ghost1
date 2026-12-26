package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.NotificationController;
import com.ghostcommunity.backend.model.AppNotification;
import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.Message;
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
    void notifyPostLikeAndComment_acrossCollegesShowsRealNameCollegeAndSection() {
        College otherCollege = College.builder().id(2L).name("Canara Eng Clg").build();
        Section otherCse = Section.builder().id(30L).name("CSE").college(otherCollege).build();
        User chirag = User.builder()
                .id(103L)
                .email("chirag@canara.edu")
                .realName("Chirag")
                .ghostName("CyberFox")
                .college(otherCollege)
                .primarySection(otherCse)
                .status(UserStatus.ACTIVE)
                .build();

        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));
        when(userRepository.findByIdWithSectionAndCollege(103L)).thenReturn(Optional.of(chirag));

        // Self-like should do nothing
        notificationService.notifyPostLike(55L, 101L, 101L, "Hello");
        verify(notificationRepository, never()).saveAll(any());

        // Chirag (Canara Eng Clg • CSE) likes Alice's post across colleges
        notificationService.notifyPostLike(55L, 101L, 103L, "[DIRECT|Alice Real] First test post!");

        ArgumentCaptor<List<AppNotification>> likeCap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(1)).saveAll(likeCap.capture());
        AppNotification likeNotif = likeCap.getValue().get(0);
        assertEquals("LIKE", likeNotif.getType());
        assertEquals("Chirag (Canara Eng Clg • CSE) liked your post", likeNotif.getTitle());
        assertEquals("First test post!", likeNotif.getBody());

        // Chirag comments on Alice's Ghost or Direct post
        notificationService.notifyPostComment(55L, 101L, 103L, "[REPLY:12] Awesome post!", "Post body");

        ArgumentCaptor<List<AppNotification>> commentCap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(2)).saveAll(commentCap.capture());
        AppNotification commentNotif = commentCap.getValue().get(0);
        assertEquals("COMMENT", commentNotif.getType());
        assertTrue(commentNotif.getTitle().contains("Chirag (Canara Eng Clg • CSE) commented"));
        assertEquals("Awesome post!", commentNotif.getBody());

        verify(messagingTemplate, times(2)).convertAndSend(eq("/topic/user/101/notifications"), ArgumentMatchers.<Object>any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyRallySectionPoints_notifiesAllBranchesWithLeaderboardTop() {
        when(userRepository.findAllActiveInCollege(1L)).thenReturn(List.of(alice, bob));

        notificationService.notifyRallySectionPoints(1L, "CSE", 5, 1, "PhantomFox", 25, "CSE", 25, true);

        ArgumentCaptor<List<AppNotification>> cap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository).saveAll(cap.capture());
        assertEquals(2, cap.getValue().size());

        AppNotification first = cap.getValue().get(0);
        assertEquals("RALLY_POINTS", first.getType());
        assertTrue(first.getTitle().contains("CSE is at the top (+5 points)!"));
        assertTrue(first.getBody().contains("Play for your branch"));

        verify(messagingTemplate).convertAndSend(eq("/topic/user/101/notifications"), ArgumentMatchers.<Object>any());
        verify(messagingTemplate).convertAndSend(eq("/topic/user/102/notifications"), ArgumentMatchers.<Object>any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyDirectMessage_handlesGhostChatAndRevealRequestWithoutLeakingRealName() {
        when(userRepository.findById(102L)).thenReturn(Optional.of(bob));

        notificationService.notifyDirectMessage(101L, 102L, "PhantomFox", "GHOST", "Meet at library", "TEXT");
        notificationService.notifyDirectMessage(101L, 102L, "PhantomFox", "GHOST", "Identity Reveal Request", "REVEAL_REQUEST");

        ArgumentCaptor<List<AppNotification>> cap = ArgumentCaptor.forClass(List.class);
        // Plain Ghost chat message must NOT be stored in the Bell table (only REVEAL_REQUEST is stored)
        verify(notificationRepository, times(1)).saveAll(cap.capture());

        AppNotification revealMsg = cap.getValue().get(0);
        assertEquals("REVEAL_REQUEST", revealMsg.getType());
        assertTrue(revealMsg.getTitle().contains("PhantomFox requested to reveal identity"));
        assertFalse(revealMsg.getTitle().contains("Alice Real"));

        notificationService.notifyIdentityRevealDeclined(101L, 102L, "PhantomFox");
        ArgumentCaptor<List<AppNotification>> declineCap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(2)).saveAll(declineCap.capture());
        AppNotification declinedMsg = declineCap.getValue().get(0);
        assertEquals("GHOST_CHAT", declinedMsg.getType());
        assertEquals("GHOST", declinedMsg.getChatMode());
        assertTrue(declinedMsg.getTitle().contains("PhantomFox declined your reveal request"));
        assertFalse(declinedMsg.getTitle().contains("Alice Real"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifySectionAndReactions_coverCommunityCollegeDirectAndGhost() {
        when(userRepository.findActiveCollegeRecipients(1L, 101L)).thenReturn(List.of(bob));
        // Plain section chat without @mention must NOT be stored in the Bell table (FCM push only)
        notificationService.notifySectionChatMessage(1L, 10L, "CSE", 101L, "PhantomFox", "", "IMAGE");

        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));
        notificationService.notifyMessageReaction("COMMUNITY", 101L, 102L, "ShadowOwl", "❤️", "https://cdn/vid.mp4", "VIDEO", 10L, "CSE");
        notificationService.notifyMessageReaction("DIRECT", 101L, 102L, "Bob Real", "🔥", "https://cdn/img.jpg", "IMAGE", 102L, null);
        notificationService.notifyMessageReaction("GHOST", 101L, 102L, "ShadowOwl", "😂", "Hey", "TEXT", 102L, null);

        ArgumentCaptor<List<AppNotification>> cap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(3)).saveAll(cap.capture());
        List<List<AppNotification>> calls = cap.getAllValues();

        AppNotification commReact = calls.get(0).get(0);
        assertEquals("SECTION_CHAT", commReact.getType());
        assertTrue(commReact.getTitle().contains("ShadowOwl reacted ❤️ to your video"));
        assertEquals("Tap to view your video", commReact.getBody());

        AppNotification directReact = calls.get(1).get(0);
        assertEquals("DM", directReact.getType());
        assertTrue(directReact.getTitle().contains("Bob Real reacted 🔥 to your photo"));
        assertEquals("Tap to view your photo", directReact.getBody());

        AppNotification ghostReact = calls.get(2).get(0);
        assertEquals("GHOST_CHAT", ghostReact.getType());
        assertTrue(ghostReact.getTitle().contains("ShadowOwl reacted 😂 to your message"));
        assertEquals("Hey", ghostReact.getBody());
        assertFalse(ghostReact.getTitle().contains("Bob Real"));
    }

    @Test
    void bellExcludesPlainChatsButKeepsActivityAndMentions() {
        UserDetailsImpl details = new UserDetailsImpl(101L, "alice@test.edu", "pwd", UserStatus.ACTIVE, 1L, List.of());
        when(authentication.getPrincipal()).thenReturn(details);
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));

        AppNotification plainDm = AppNotification.builder()
                .id(10L).recipient(alice).type("DM")
                .title("\uD83D\uDCAC Ananth Naik").body("ninge holiday ala ivatty").isRead(false).createdAt(LocalDateTime.now()).build();
        AppNotification plainGhost = AppNotification.builder()
                .id(11L).recipient(alice).type("GHOST_CHAT")
                .title("\uD83D\uDC7B Ghost message from ShadowOwl").body("secret").isRead(false).createdAt(LocalDateTime.now()).build();
        AppNotification plainSection = AppNotification.builder()
                .id(12L).recipient(alice).type("SECTION_CHAT")
                .title("#CSD-2022-A • ShadowOwl").body("hello everyone").isRead(false).createdAt(LocalDateTime.now()).build();
        AppNotification mentionSection = AppNotification.builder()
                .id(13L).recipient(alice).type("SECTION_CHAT")
                .title("#CSD-2022-A • ShadowOwl").body("Hey @PhantomFox check this").isRead(false).createdAt(LocalDateTime.now()).build();
        AppNotification reactionDm = AppNotification.builder()
                .id(14L).recipient(alice).type("DM")
                .title("\uD83D\uDCAC Bob Real reacted ❤️ to your message").body("Hey").isRead(false).createdAt(LocalDateTime.now()).build();
        AppNotification postLike = AppNotification.builder()
                .id(15L).recipient(alice).type("LIKE")
                .title("Ananth Naik liked your post").body("welocme").isRead(false).createdAt(LocalDateTime.now()).build();

        when(notificationRepository.findByRecipientIdOrderByCreatedAtDesc(eq(101L), any(PageRequest.class)))
                .thenReturn(List.of(plainDm, plainGhost, plainSection, mentionSection, reactionDm, postLike));

        ResponseEntity<?> listResp = notificationController.getMyNotifications(50);
        assertEquals(HttpStatus.OK, listResp.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) listResp.getBody();
        assertNotNull(body);
        assertEquals(3L, body.get("unreadCount"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) body.get("notifications");
        assertEquals(3, rows.size());
        assertEquals(13L, rows.get(0).get("id"));
        assertEquals(14L, rows.get(1).get("id"));
        assertEquals(15L, rows.get(2).get("id"));

        ResponseEntity<?> unreadResp = notificationController.getUnreadCount();
        @SuppressWarnings("unchecked")
        Map<String, Object> unreadBody = (Map<String, Object>) unreadResp.getBody();
        assertEquals(3L, unreadBody.get("unreadCount"));

        // Plain All-College and Direct chat sends do not write to Bell, while FCM preference routing still allows push
        NotificationService spySvc = spy(notificationService);
        when(userRepository.findActiveCollegeRecipients(1L, 102L)).thenReturn(List.of(alice));
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));
        spySvc.notifyDirectMessage(102L, 101L, "Bob Real", "DIRECT", "Hi Alice", "TEXT");
        spySvc.notifyAllCollegeChatMessage(1L, 102L, "ShadowOwl", "ECE", "All college hello", "TEXT");
        verify(spySvc, times(2)).deliverPushOnly(anyList(), anyString(), anyString(), anyString(), anyString(), anyMap());
        verify(notificationRepository, never()).saveAll(any());
    }

    @Test
    void notificationController_registersTokenAndReturnsList() {
        UserDetailsImpl details = new UserDetailsImpl(101L, "alice@test.edu", "pwd", UserStatus.ACTIVE, 1L, List.of());
        when(authentication.getPrincipal()).thenReturn(details);
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));

        ResponseEntity<?> regResp = notificationController.registerFcmToken(Map.of("token", "fcm_abc_123"));
        assertEquals(HttpStatus.OK, regResp.getStatusCode());
        assertEquals("fcm_abc_123", alice.getFcmToken());
        verify(userRepository).clearTokenFromOtherUsers("fcm_abc_123", 101L);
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

    @Test
    @SuppressWarnings("unchecked")
    void notifyPostLike_hidesSharedPlaceholderAndUsesMediaSpecificWording() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));
        when(userRepository.findByIdWithSectionAndCollege(102L)).thenReturn(Optional.of(bob));

        // Captionless or legacy "Shared a video" post -> clean wording without "Shared a video" in body
        notificationService.notifyPostLike(70L, 101L, 102L, "[DIRECT|Alice] Shared a video", "VIDEO", true, false);
        // Captionless photo post -> clean wording without "Shared a photo" in body
        notificationService.notifyPostLike(71L, 101L, 102L, "", "IMAGE", false, true);
        // Video with real user caption -> preserves real caption in body
        notificationService.notifyPostLike(72L, 101L, 102L, "College fest dance!", "VIDEO", true, false);

        ArgumentCaptor<List<AppNotification>> cap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(3)).saveAll(cap.capture());
        List<List<AppNotification>> calls = cap.getAllValues();

        AppNotification vidPlaceholder = calls.get(0).get(0);
        assertEquals("Bob Real (ATME College • ECE) liked your video", vidPlaceholder.getTitle());
        assertEquals("Tap to view your video", vidPlaceholder.getBody());

        AppNotification photoEmpty = calls.get(1).get(0);
        assertEquals("Bob Real (ATME College • ECE) liked your photo", photoEmpty.getTitle());
        assertEquals("Tap to view your photo", photoEmpty.getBody());

        AppNotification vidWithCaption = calls.get(2).get(0);
        assertEquals("Bob Real (ATME College • ECE) liked your video", vidWithCaption.getTitle());
        assertEquals("College fest dance!", vidWithCaption.getBody());
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyCommentReplyAndLike_followInstagramStyleAndSkipSelf() {
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));
        when(userRepository.findByIdWithSectionAndCollege(102L)).thenReturn(Optional.of(bob));

        // Self-reply and self-like should not notify
        notificationService.notifyCommentReply(55L, 101L, 101L, "Self reply", "Original comment");
        notificationService.notifyCommentLike(55L, 9L, 101L, 101L, "Original comment");
        verify(notificationRepository, never()).saveAll(any());

        // Bob replies to Alice's comment
        notificationService.notifyCommentReply(55L, 101L, 102L, "[DIRECT|Bob Real] [REPLY:9] Totally agree!", "Nice photo");
        // Bob likes Alice's comment
        notificationService.notifyCommentLike(55L, 9L, 101L, 102L, "[DIRECT|Alice Real] Nice photo");

        ArgumentCaptor<List<AppNotification>> cap = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository, times(2)).saveAll(cap.capture());
        List<List<AppNotification>> calls = cap.getAllValues();

        AppNotification replyNotif = calls.get(0).get(0);
        assertEquals("COMMENT", replyNotif.getType());
        assertEquals("\uD83D\uDCAC Bob Real (ATME College • ECE) replied to your comment", replyNotif.getTitle());
        assertEquals("Totally agree!", replyNotif.getBody());

        AppNotification likeNotif = calls.get(1).get(0);
        assertEquals("LIKE", likeNotif.getType());
        assertEquals("Bob Real (ATME College • ECE) liked your comment", likeNotif.getTitle());
        assertEquals("Nice photo", likeNotif.getBody());
    }

    @Test
    void notificationPreferences_getPutAndFilterRespectUserSettings() {
        UserDetailsImpl details = new UserDetailsImpl(101L, "alice@test.edu", "pwd", UserStatus.ACTIVE, 1L, List.of());
        when(authentication.getPrincipal()).thenReturn(details);
        when(userRepository.findById(101L)).thenReturn(Optional.of(alice));

        // Update preferences: disable Section & DM, keep Mentions/Reveals ON, disable Sound
        ResponseEntity<?> putResp = notificationController.updatePreferences(Map.of(
                "sectionNotifications", false,
                "dmNotifications", false,
                "mentionNotifications", true,
                "soundEnabled", false
        ));
        assertEquals(HttpStatus.OK, putResp.getStatusCode());
        assertFalse(alice.isNotifySectionMessages());
        assertFalse(alice.isNotifyDirectMessages());
        assertTrue(alice.isNotifyMentionsAndReveals());
        assertFalse(alice.isNotifySoundEnabled());

        // Normal section chat and DM should be filtered out, while @PhantomFox mention & REVEAL_REQUEST stay allowed
        when(userRepository.findActiveCollegeRecipients(1L, 102L)).thenReturn(List.of(alice));
        notificationService.notifySectionChatMessage(1L, 10L, "CSE", 102L, "ShadowOwl", "Regular message", "TEXT");
        notificationService.notifyDirectMessage(102L, 101L, "Bob Real", "DIRECT", "Hi Alice", "TEXT");
        verify(notificationRepository, never()).saveAll(any());

        // Section message mentioning @PhantomFox still notifies Alice
        notificationService.notifySectionChatMessage(1L, 10L, "CSE", 102L, "ShadowOwl", "Hey @PhantomFox check this", "TEXT");
        // Reveal request still notifies Alice
        notificationService.notifyDirectMessage(102L, 101L, "ShadowOwl", "GHOST", "Identity Reveal Request", "REVEAL_REQUEST");
        verify(notificationRepository, times(2)).saveAll(any());
    }

    @Test
    void stickerMessages_andSectionReplies_preserveStickerPreviewAndGhostPrivacy() {
        assertEquals("\uD83E\uDE75 Sent a sticker",
                NotificationService.formatChatPreview("builtin:ghost_wave", "STICKER"));
        assertEquals("your sticker",
                NotificationService.describeMessageTarget("https://cdn.example.com/sticker.png", "STICKER"));
        assertEquals("Tap to view your sticker",
                NotificationService.formatReactionPreview("builtin:ghost_wave", "STICKER"));

        Message sectionSticker = Message.builder()
                .id(77L)
                .author(bob)
                .college(college)
                .destinationSection(ece)
                .content("builtin:ghost_laugh")
                .messageType("STICKER")
                .build();
        var resolved = com.ghostcommunity.backend.service.ChatReplyHelper.resolveSectionReply(
                Optional.of(sectionSticker),
                1L,
                20L,
                77L,
                "Bob Real", // spoofed real name from client must be overridden by server
                "anything",
                "TEXT"
        );
        assertEquals(77L, resolved.messageId());
        assertEquals("ShadowOwl", resolved.sender());
        assertEquals("\uD83E\uDE75 Sticker", resolved.preview());
        assertEquals("STICKER", resolved.type());
    }
}
