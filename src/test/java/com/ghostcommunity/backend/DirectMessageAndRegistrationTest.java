package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.AuthController;
import com.ghostcommunity.backend.controller.DirectMessageController;
import com.ghostcommunity.backend.controller.ProfileController;
import com.ghostcommunity.backend.model.DirectMessage;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.payload.LoginRequest;
import com.ghostcommunity.backend.payload.SignupRequest;
import com.ghostcommunity.backend.repository.DirectMessageRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DirectMessageAndRegistrationTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private DirectMessageRepository dmRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Mock
    private org.springframework.security.authentication.AuthenticationManager authenticationManager;

    @Mock
    private Authentication authentication;

    @Mock
    private SecurityContext securityContext;

    @InjectMocks
    private AuthController authController;

    @InjectMocks
    private DirectMessageController dmController;

    @InjectMocks
    private ProfileController profileController;

    private User currentUser;
    private User partnerUser;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        currentUser = User.builder()
                .id(1L)
                .email("me@college.edu")
                .realName("Alice Smith")
                .ghostName("ShadowAlice")
                .status(UserStatus.ACTIVE)
                .build();

        partnerUser = User.builder()
                .id(2L)
                .email("dhanush646452@gmail.com")
                .realName("Dhanush R")
                .ghostName("Jannu")
                .profileImageUrl("https://cdn.example.com/dhanush.jpg")
                .status(UserStatus.ACTIVE)
                .build();

        UserDetailsImpl userDetails = UserDetailsImpl.build(currentUser);
        when(securityContext.getAuthentication()).thenReturn(authentication);
        when(authentication.getPrincipal()).thenReturn(userDetails);
        SecurityContextHolder.setContext(securityContext);

        when(userRepository.findById(1L)).thenReturn(Optional.of(currentUser));
        when(userRepository.findById(2L)).thenReturn(Optional.of(partnerUser));
    }

    @Test
    void testRegistration_SavesExplicitRealName() {
        SignupRequest request = new SignupRequest();
        request.setEmail("newstudent@college.edu");
        request.setPassword("securePassword123");
        request.setRealName("Dhanush R");

        when(userRepository.existsByEmail("newstudent@college.edu")).thenReturn(false);
        when(passwordEncoder.encode("securePassword123")).thenReturn("encodedHash");
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ResponseEntity<?> response = authController.registerUser(request);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(userCaptor.capture());
        User savedUser = userCaptor.getValue();

        assertEquals("Dhanush R", savedUser.getRealName());
        assertEquals("newstudent@college.edu", savedUser.getEmail());
    }

    @Test
    void testRegistration_FallsBackGracefullyWhenRealNameMissing() {
        SignupRequest request = new SignupRequest();
        request.setEmail("chirag02@college.edu");
        request.setPassword("securePassword123");
        request.setRealName("   "); // empty / blank

        when(userRepository.existsByEmail("chirag02@college.edu")).thenReturn(false);
        when(passwordEncoder.encode(any())).thenReturn("hash");
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ResponseEntity<?> response = authController.registerUser(request);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(userCaptor.capture());
        User savedUser = userCaptor.getValue();

        assertEquals("Chirag02", savedUser.getRealName());
    }

    @Test
    void testDirectInbox_ReturnsPartnerRealNameAndProfilePhoto() {
        DirectMessage dm = DirectMessage.builder()
                .id(100L)
                .sender(currentUser)
                .receiver(partnerUser)
                .content("Hey Dhanush, see you in lab!")
                .chatMode("DIRECT")
                .createdAt(LocalDateTime.now())
                .build();

        when(dmRepository.findAllUserMessagesByMode(1L, "DIRECT")).thenReturn(List.of(dm));

        ResponseEntity<?> response = dmController.getInbox("DIRECT");
        assertEquals(HttpStatus.OK, response.getStatusCode());

        List<?> list = (List<?>) response.getBody();
        assertNotNull(list);
        assertEquals(1, list.size());

        // Cast to InboxDto record
        Object item = list.get(0);
        assertTrue(item.toString().contains("Dhanush R"));
        assertTrue(item.toString().contains("https://cdn.example.com/dhanush.jpg"));
        // Ensure Ghost handle Jannu is NOT used as the real name
        assertFalse(item.toString().contains("partnerRealName=Jannu"));
    }

    @Test
    void testGhostInbox_KeepsRealIdentityAnonymous() {
        DirectMessage dm = DirectMessage.builder()
                .id(200L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Ghost whisper message")
                .chatMode("GHOST")
                .createdAt(LocalDateTime.now())
                .build();

        when(dmRepository.findAllUserMessagesByMode(1L, "GHOST")).thenReturn(List.of(dm));

        ResponseEntity<?> response = dmController.getInbox("GHOST");
        assertEquals(HttpStatus.OK, response.getStatusCode());

        List<?> list = (List<?>) response.getBody();
        assertNotNull(list);
        assertEquals(1, list.size());

        Object item = list.get(0);
        assertTrue(item.toString().contains("Jannu"));
        // Ghost inbox hides real name & profile pic
        assertFalse(item.toString().contains("partnerRealName=Dhanush R"));
        assertFalse(item.toString().contains("partnerProfileImageUrl=https://cdn.example.com/dhanush.jpg"));
    }

    @Test
    void testDirectChatHistory_DisplaysRealNameForSender() {
        DirectMessage dm = DirectMessage.builder()
                .id(300L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Hello direct from Dhanush")
                .messageType("TEXT")
                .chatMode("DIRECT")
                .createdAt(LocalDateTime.now())
                .build();

        when(dmRepository.findChatHistoryByMode(1L, 2L, "DIRECT")).thenReturn(List.of(dm));

        ResponseEntity<?> response = dmController.getHistory(2L, "DIRECT");
        assertEquals(HttpStatus.OK, response.getStatusCode());

        List<ChatResponsePayload> payloads = (List<ChatResponsePayload>) response.getBody();
        assertNotNull(payloads);
        assertEquals(1, payloads.size());

        ChatResponsePayload payload = payloads.get(0);
        assertEquals("Dhanush R", payload.getGhostName()); // In DIRECT mode, ghostName field holds real name
        assertNotEquals("Jannu", payload.getGhostName());
    }

    @Test
    void testUpdateProfile_AllowsUserToUpdateRealName() {
        ResponseEntity<?> response = profileController.updateProfile(Map.of("realName", "Dhanush Raj"));
        assertEquals(HttpStatus.OK, response.getStatusCode());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertEquals("Dhanush Raj", captor.getValue().getRealName());
    }

    @Test
    void testGetUnreadCounts_ReturnsDirectGhostAndTotalCounts() {
        when(dmRepository.countTotalUnread(1L)).thenReturn(6L);
        when(dmRepository.countTotalUnreadByMode(1L, "DIRECT")).thenReturn(4L);
        when(dmRepository.countTotalUnreadByMode(1L, "GHOST")).thenReturn(2L);

        ResponseEntity<?> response = dmController.getUnreadCounts();
        assertEquals(HttpStatus.OK, response.getStatusCode());

        Map<?, ?> map = (Map<?, ?>) response.getBody();
        assertNotNull(map);
        assertEquals(6L, map.get("totalUnread"));
        assertEquals(4L, map.get("directUnread"));
        assertEquals(2L, map.get("ghostUnread"));
    }

    @Test
    void testMarkAsRead_MarksPartnerMessagesRead() {
        when(dmRepository.markMessagesAsRead(1L, 2L, "DIRECT")).thenReturn(3);

        ResponseEntity<?> response = dmController.markAsRead(2L, "DIRECT");
        assertEquals(HttpStatus.OK, response.getStatusCode());

        Map<?, ?> map = (Map<?, ?>) response.getBody();
        assertNotNull(map);
        assertEquals(true, map.get("success"));
        assertEquals(3, map.get("markedCount"));
        verify(dmRepository).markMessagesAsRead(1L, 2L, "DIRECT");
    }

    @Test
    void testGetInbox_IncludesUnreadCountPerPartner() {
        DirectMessage dm = DirectMessage.builder()
                .id(400L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Hey there, unread message!")
                .chatMode("DIRECT")
                .createdAt(LocalDateTime.now())
                .build();

        when(dmRepository.findAllUserMessagesByMode(1L, "DIRECT")).thenReturn(List.of(dm));
        when(dmRepository.countUnreadMessagesFromPartner(1L, 2L, "DIRECT")).thenReturn(5L);

        ResponseEntity<?> response = dmController.getInbox("DIRECT");
        assertEquals(HttpStatus.OK, response.getStatusCode());

        List<?> list = (List<?>) response.getBody();
        assertNotNull(list);
        assertEquals(1, list.size());
        assertTrue(list.get(0).toString().contains("unreadCount=5"));
    }

    @Test
    void testSendMessage_IncludesChatModeInBroadcastPayloads() {
        when(dmRepository.save(any(DirectMessage.class))).thenAnswer(inv -> {
            DirectMessage dm = inv.getArgument(0);
            dm.setId(701L);
            return dm;
        });

        ResponseEntity<?> directResp = dmController.sendMessage(2L, "DIRECT", Map.of("content", "hello direct"));
        assertEquals(HttpStatus.OK, directResp.getStatusCode());
        ChatResponsePayload directBody = (ChatResponsePayload) directResp.getBody();
        assertNotNull(directBody);
        assertEquals("DIRECT", directBody.getChatMode());
        assertEquals("Alice Smith", directBody.getGhostName());

        ArgumentCaptor<ChatResponsePayload> payloadCaptor = ArgumentCaptor.forClass(ChatResponsePayload.class);
        verify(messagingTemplate).convertAndSend(eq("/topic/user/2"), payloadCaptor.capture());
        assertEquals("DIRECT", payloadCaptor.getValue().getChatMode());

        ResponseEntity<?> ghostResp = dmController.sendMessage(2L, "GHOST", Map.of("content", "tata ghost"));
        assertEquals(HttpStatus.OK, ghostResp.getStatusCode());
        ChatResponsePayload ghostBody = (ChatResponsePayload) ghostResp.getBody();
        assertNotNull(ghostBody);
        assertEquals("GHOST", ghostBody.getChatMode());
        assertEquals("ShadowAlice", ghostBody.getGhostName());
    }

    @Test
    void testReactToMessage_IncludesChatModeInBroadcastPayload() {
        DirectMessage dm = DirectMessage.builder()
                .id(888L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Secret note")
                .chatMode("GHOST")
                .build();
        when(dmRepository.findById(888L)).thenReturn(Optional.of(dm));

        ResponseEntity<?> resp = dmController.reactToMessage(888L, Map.of("emoji", "❤️"));
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        Map<?, ?> body = (Map<?, ?>) resp.getBody();
        assertNotNull(body);
        assertEquals("REACTION", body.get("action"));
        assertEquals("GHOST", body.get("chatMode"));
    }

    @Test
    void testLogin_ReturnsSpecificErrorForWrongPasswordVsUnknownEmail() {
        when(authenticationManager.authenticate(any()))
                .thenThrow(new org.springframework.security.authentication.BadCredentialsException("Bad credentials"));

        // Case 1: Email exists -> wrong password message
        when(userRepository.existsByEmail("alice@college.edu")).thenReturn(true);
        LoginRequest wrongPassReq = new LoginRequest();
        wrongPassReq.setEmail("  Alice@College.edu ");
        wrongPassReq.setPassword("wrong");
        ResponseEntity<?> wrongPassResp = authController.authenticateUser(wrongPassReq);
        assertEquals(HttpStatus.UNAUTHORIZED, wrongPassResp.getStatusCode());
        assertEquals("Incorrect password. Please try again or use Forgot Password.",
                ((Map<?, ?>) wrongPassResp.getBody()).get("error"));

        // Case 2: Email does not exist -> account not found message
        when(userRepository.existsByEmail("unknown@college.edu")).thenReturn(false);
        when(userRepository.findByEmailIgnoreCase("unknown@college.edu")).thenReturn(Optional.empty());
        LoginRequest unknownReq = new LoginRequest();
        unknownReq.setEmail("unknown@college.edu");
        unknownReq.setPassword("secret");
        ResponseEntity<?> unknownResp = authController.authenticateUser(unknownReq);
        assertEquals(HttpStatus.UNAUTHORIZED, unknownResp.getStatusCode());
        assertEquals("No Ghost account found with this email. Please register first.",
                ((Map<?, ?>) unknownResp.getBody()).get("error"));
    }

    @Test
    void testRegistration_NormalizesEmailBeforeDuplicateCheckAndCachesUserCount() {
        SignupRequest req1 = new SignupRequest();
        req1.setEmail("  MixedCase@College.edu ");
        req1.setPassword("securePass123");
        req1.setRealName("Test Student");

        when(userRepository.existsByEmail("mixedcase@college.edu")).thenReturn(false);
        when(userRepository.count()).thenReturn(10L);
        when(passwordEncoder.encode(any())).thenReturn("hash");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        ResponseEntity<?> r1 = authController.registerUser(req1);
        assertEquals(HttpStatus.OK, r1.getStatusCode());

        SignupRequest req2 = new SignupRequest();
        req2.setEmail("second@college.edu");
        req2.setPassword("securePass123");
        req2.setRealName("Second Student");
        when(userRepository.existsByEmail("second@college.edu")).thenReturn(false);

        ResponseEntity<?> r2 = authController.registerUser(req2);
        assertEquals(HttpStatus.OK, r2.getStatusCode());
        verify(userRepository, times(1)).count();
    }

    @Test
    void testSendDirectAndGhostReplies_EnforcePerModeSenderPrivacyAndStickerType() {
        DirectMessage targetMsg = DirectMessage.builder()
                .id(501L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Are you coming to lab?")
                .messageType("TEXT")
                .chatMode("GHOST")
                .build();
        when(dmRepository.findById(501L)).thenReturn(Optional.of(targetMsg));
        when(dmRepository.save(any(DirectMessage.class))).thenAnswer(inv -> {
            DirectMessage saved = inv.getArgument(0);
            saved.setId(502L);
            return saved;
        });

        // Ghost reply: even if client sent a leaked real name in replyToSender, server resolves strictly to Ghost Name
        ResponseEntity<?> ghostResp = dmController.sendMessage(
                2L,
                "GHOST",
                Map.of(
                        "content", "builtin:ghost_wave",
                        "messageType", "STICKER",
                        "replyToMessageId", "501",
                        "replyToSender", "Bob RealName"
                )
        );
        assertEquals(HttpStatus.OK, ghostResp.getStatusCode());
        ChatResponsePayload ghostBody = (ChatResponsePayload) ghostResp.getBody();
        assertNotNull(ghostBody);
        assertEquals("STICKER", ghostBody.getMessageType());
        assertEquals("builtin:ghost_wave", ghostBody.getContent());
        assertEquals(501L, ghostBody.getReplyToMessageId());
        assertEquals("Jannu", ghostBody.getReplyToSender());
        assertEquals("Are you coming to lab?", ghostBody.getReplyToPreview());
        assertEquals("TEXT", ghostBody.getReplyToType());

        // Direct reply: resolves to partner's Real Name
        ResponseEntity<?> directResp = dmController.sendMessage(
                2L,
                "DIRECT",
                Map.of(
                        "content", "On my way!",
                        "messageType", "TEXT",
                        "replyToMessageId", "501"
                )
        );
        assertEquals(HttpStatus.OK, directResp.getStatusCode());
        ChatResponsePayload directBody = (ChatResponsePayload) directResp.getBody();
        assertNotNull(directBody);
        assertEquals(501L, directBody.getReplyToMessageId());
        assertEquals("Dhanush R", directBody.getReplyToSender());
    }

    @Test
    void testDmSeenTicks_PresenceDotAndTypingIndicator() {
        // Wire live PresenceService
        com.ghostcommunity.backend.service.PresenceService ps = new com.ghostcommunity.backend.service.PresenceService();
        ps.updateActivity(2L, 10L);
        org.springframework.test.util.ReflectionTestUtils.setField(dmController, "presenceService", ps);

        // 1. Presence check returns partner online
        ResponseEntity<?> presenceResp = dmController.getPartnerPresence(2L);
        assertEquals(HttpStatus.OK, presenceResp.getStatusCode());
        assertEquals(true, ((Map<?, ?>) presenceResp.getBody()).get("isOnline"));

        // 2. Inbox includes partnerOnline = true (in both DIRECT and GHOST, still hiding real name in GHOST)
        DirectMessage inboxMsg = DirectMessage.builder()
                .id(700L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Hey!")
                .messageType("TEXT")
                .chatMode("GHOST")
                .isRead(false)
                .createdAt(LocalDateTime.now())
                .build();
        when(dmRepository.findAllUserMessagesByMode(1L, "GHOST")).thenReturn(List.of(inboxMsg));
        ResponseEntity<?> inboxResp = dmController.getInbox("GHOST");
        List<?> inboxList = (List<?>) inboxResp.getBody();
        assertNotNull(inboxList);
        assertTrue(inboxList.get(0).toString().contains("partnerOnline=true"));

        // 3. History populates isSeen from isRead and broadcasts DM_READ when marked > 0
        DirectMessage readMsg = DirectMessage.builder()
                .id(701L)
                .sender(currentUser)
                .receiver(partnerUser)
                .content("Did you see this?")
                .messageType("TEXT")
                .chatMode("GHOST")
                .isRead(true)
                .createdAt(LocalDateTime.now())
                .build();
        when(dmRepository.findChatHistoryByMode(1L, 2L, "GHOST")).thenReturn(List.of(readMsg));
        when(dmRepository.markMessagesAsRead(1L, 2L, "GHOST")).thenReturn(1);

        ResponseEntity<?> histResp = dmController.getHistory(2L, "GHOST");
        List<?> histPayloads = (List<?>) histResp.getBody();
        assertNotNull(histPayloads);
        ChatResponsePayload item = (ChatResponsePayload) histPayloads.get(0);
        assertEquals(true, item.getIsSeen());

        ArgumentCaptor<Object> wsCaptor = ArgumentCaptor.forClass(Object.class);
        verify(messagingTemplate, atLeastOnce()).convertAndSend(eq("/topic/user/2"), wsCaptor.capture());
        boolean hasDmRead = wsCaptor.getAllValues().stream()
                .anyMatch(p -> p instanceof Map<?, ?> m && "DM_READ".equals(m.get("action")) && "GHOST".equals(m.get("chatMode")));
        assertTrue(hasDmRead);

        // 4. Typing indicator broadcasts TYPING with Ghost Name in GHOST mode and Real Name in DIRECT mode
        dmController.handleDmTyping(2L, Map.of("isTyping", true, "chatMode", "GHOST"), authentication);
        dmController.handleDmTyping(2L, Map.of("isTyping", true, "chatMode", "DIRECT"), authentication);

        ArgumentCaptor<Object> typingCaptor = ArgumentCaptor.forClass(Object.class);
        verify(messagingTemplate, atLeast(3)).convertAndSend(eq("/topic/user/2"), typingCaptor.capture());
        boolean ghostTypingOk = typingCaptor.getAllValues().stream()
                .anyMatch(p -> p instanceof Map<?, ?> m
                        && "TYPING".equals(m.get("action"))
                        && "GHOST".equals(m.get("chatMode"))
                        && "ShadowAlice".equals(m.get("displayName")));
        boolean directTypingOk = typingCaptor.getAllValues().stream()
                .anyMatch(p -> p instanceof Map<?, ?> m
                        && "TYPING".equals(m.get("action"))
                        && "DIRECT".equals(m.get("chatMode"))
                        && "Alice Smith".equals(m.get("displayName")));
        assertTrue(ghostTypingOk);
        assertTrue(directTypingOk);
    }

    @Test
    void testGetInbox_MarksLastMessageSentByMeForRevealRequests() {
        DirectMessage sentReveal = DirectMessage.builder()
                .id(710L)
                .sender(currentUser)
                .receiver(partnerUser)
                .content("Identity Reveal Request")
                .messageType("REVEAL_REQUEST")
                .chatMode("GHOST")
                .isRead(false)
                .createdAt(LocalDateTime.now())
                .build();
        when(dmRepository.findAllUserMessagesByMode(1L, "GHOST")).thenReturn(List.of(sentReveal));
        when(dmRepository.countUnreadMessagesFromPartner(1L, 2L, "GHOST")).thenReturn(0L);

        ResponseEntity<?> senderInboxResp = dmController.getInbox("GHOST");
        List<?> senderList = (List<?>) senderInboxResp.getBody();
        assertNotNull(senderList);
        assertTrue(senderList.get(0).toString().contains("lastMessageSentByMe=true"));
        assertTrue(senderList.get(0).toString().contains("unreadCount=0"));

        DirectMessage receivedReveal = DirectMessage.builder()
                .id(711L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Identity Reveal Request")
                .messageType("REVEAL_REQUEST")
                .chatMode("GHOST")
                .isRead(false)
                .createdAt(LocalDateTime.now())
                .build();
        when(dmRepository.findAllUserMessagesByMode(1L, "GHOST")).thenReturn(List.of(receivedReveal));
        when(dmRepository.countUnreadMessagesFromPartner(1L, 2L, "GHOST")).thenReturn(1L);

        ResponseEntity<?> recvInboxResp = dmController.getInbox("GHOST");
        List<?> recvList = (List<?>) recvInboxResp.getBody();
        assertNotNull(recvList);
        assertTrue(recvList.get(0).toString().contains("lastMessageSentByMe=false"));
        assertTrue(recvList.get(0).toString().contains("unreadCount=1"));
    }

    @Test
    void testGhostToRealThreadIsolatesIdentitiesAndNeverLeaksPartnerGhostName() {
        // 1. currentUser (1, Alice Smith / PhantomFox) initiates Ghost chat targeting partnerUser (2, Dhanush R / Jannu) via Real Profile ("G2R")
        when(dmRepository.save(any(DirectMessage.class))).thenAnswer(inv -> {
            DirectMessage m = inv.getArgument(0);
            m.setId(801L);
            m.setCreatedAt(LocalDateTime.now());
            return m;
        });
        ResponseEntity<?> sendResp = dmController.sendMessage(
                2L,
                "GHOST",
                "G2R",
                Map.of("content", "Secret hi to Dhanush", "messageType", "TEXT")
        );
        assertEquals(HttpStatus.OK, sendResp.getStatusCode());
        com.ghostcommunity.backend.payload.ChatResponsePayload sentPayload =
                (com.ghostcommunity.backend.payload.ChatResponsePayload) sendResp.getBody();
        assertNotNull(sentPayload);
        assertEquals("G2R_1_2", sentPayload.getThreadKey());
        assertEquals(Boolean.TRUE, sentPayload.getPartnerRealKnown());
        // WebSocket broadcast to partnerUser (2) must show Alice's Ghost name ("ShadowAlice"), never "Alice Smith"
        verify(messagingTemplate).convertAndSend(
                eq("/topic/user/2"),
                argThat((Object p) -> p instanceof com.ghostcommunity.backend.payload.ChatResponsePayload payload
                        && "ShadowAlice".equals(payload.getGhostName())
                        && "G2R_1_2".equals(payload.getThreadKey())
                        && Boolean.FALSE.equals(payload.getPartnerRealKnown()))
        );

        // 2. When Dhanush (partnerUser=2) replies inside G2R_1_2, Alice (1) sees "Dhanush R" in history & never "Jannu"
        DirectMessage g2rMsg = DirectMessage.builder()
                .id(802L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Who is this?")
                .chatMode("GHOST")
                .threadKey("G2R_1_2")
                .createdAt(LocalDateTime.now())
                .build();
        DirectMessage g2gMsg = DirectMessage.builder()
                .id(803L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Saw your ghost post!")
                .chatMode("GHOST")
                .threadKey("G2G")
                .createdAt(LocalDateTime.now().minusMinutes(1))
                .build();
        DirectMessage reverseG2rMsg = DirectMessage.builder()
                .id(804L)
                .sender(partnerUser)
                .receiver(currentUser)
                .content("Secret from Dhanush to Alice")
                .chatMode("GHOST")
                .threadKey("G2R_2_1")
                .createdAt(LocalDateTime.now().minusMinutes(2))
                .build();

        when(dmRepository.findAllUserMessagesByMode(1L, "GHOST"))
                .thenReturn(List.of(g2rMsg, g2gMsg, reverseG2rMsg));

        ResponseEntity<?> inboxResp = dmController.getInbox("GHOST");
        List<?> inbox = (List<?>) inboxResp.getBody();
        assertNotNull(inbox);
        // Must stay 3 separate Ghost inbox boxes (G2R_1_2, G2G, G2R_2_1)
        assertEquals(3, inbox.size());

        String g2rEntry = inbox.get(0).toString();
        assertTrue(g2rEntry.contains("threadKey=G2R_1_2"));
        assertTrue(g2rEntry.contains("partnerRealKnown=true"));
        assertTrue(g2rEntry.contains("partnerGhostName=Dhanush R"));
        assertFalse(g2rEntry.contains("Jannu")); // Never leaks Dhanush's Ghost Name in G2R_1_2!

        String g2gEntry = inbox.get(1).toString();
        assertTrue(g2gEntry.contains("threadKey=G2G"));
        assertTrue(g2gEntry.contains("partnerRealKnown=false"));
        assertTrue(g2gEntry.contains("partnerGhostName=Jannu"));

        String revEntry = inbox.get(2).toString();
        assertTrue(revEntry.contains("threadKey=G2R_2_1"));
        assertTrue(revEntry.contains("partnerRealKnown=false"));
        assertTrue(revEntry.contains("partnerGhostName=Jannu"));

        // 3. History for G2R_1_2 only includes G2R_1_2 messages and resolves partner label as "Dhanush R"
        when(dmRepository.findChatHistoryByMode(1L, 2L, "GHOST"))
                .thenReturn(List.of(g2rMsg, g2gMsg, reverseG2rMsg));
        ResponseEntity<?> histResp = dmController.getHistory(2L, "GHOST", "G2R_1_2");
        List<?> hist = (List<?>) histResp.getBody();
        assertNotNull(hist);
        assertEquals(1, hist.size());
        com.ghostcommunity.backend.payload.ChatResponsePayload histItem =
                (com.ghostcommunity.backend.payload.ChatResponsePayload) hist.get(0);
        assertEquals("Dhanush R", histItem.getGhostName());
        assertEquals("G2R_1_2", histItem.getThreadKey());
        assertEquals(Boolean.TRUE, histItem.getPartnerRealKnown());
    }
}
