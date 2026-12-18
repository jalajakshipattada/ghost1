package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.DirectMessageController;
import com.ghostcommunity.backend.controller.PollController;
import com.ghostcommunity.backend.model.*;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import com.ghostcommunity.backend.repository.*;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.NotificationService;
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

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ChatPollAndRejectRevealTest {

    @Mock
    private PollRepository pollRepository;

    @Mock
    private PollOptionRepository pollOptionRepository;

    @Mock
    private PollVoteRepository pollVoteRepository;

    @Mock
    private DirectMessageRepository dmRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private Authentication authentication;

    @Mock
    private SecurityContext securityContext;

    @InjectMocks
    private PollController pollController;

    @InjectMocks
    private DirectMessageController directMessageController;

    private User me;
    private User partner;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        me = User.builder()
                .id(1L)
                .email("me@test.com")
                .ghostName("PhantomMe")
                .realName("Real Me")
                .build();

        partner = User.builder()
                .id(2L)
                .email("partner@test.com")
                .ghostName("ShadowPartner")
                .realName("Real Partner")
                .build();

        UserDetailsImpl userDetails = UserDetailsImpl.build(me);

        when(securityContext.getAuthentication()).thenReturn(authentication);
        when(authentication.getPrincipal()).thenReturn(userDetails);
        SecurityContextHolder.setContext(securityContext);

        when(userRepository.findById(1L)).thenReturn(Optional.of(me));
        when(userRepository.findById(2L)).thenReturn(Optional.of(partner));
    }

    @Test
    void testCreatePollSuccess() {
        PollController.CreatePollRequest req = new PollController.CreatePollRequest(
                "Best coding language?",
                List.of("Java", "Dart", "Rust")
        );

        when(pollRepository.save(any(Poll.class))).thenAnswer(inv -> {
            Poll p = inv.getArgument(0);
            return Poll.builder().id(100L).question(p.getQuestion()).author(p.getAuthor()).build();
        });

        when(pollOptionRepository.save(any(PollOption.class))).thenAnswer(inv -> {
            PollOption opt = inv.getArgument(0);
            return PollOption.builder().id(new Random().nextLong(1000) + 1).text(opt.getText()).poll(opt.getPoll()).voteCount(0).build();
        });

        ResponseEntity<?> response = pollController.createPoll(req);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertNotNull(body);
        assertEquals(100L, body.get("pollId"));
        assertEquals("Best coding language?", body.get("question"));
        List<?> options = (List<?>) body.get("options");
        assertEquals(3, options.size());
    }

    @Test
    void testGetPollWithVoteStatus() {
        Poll poll = Poll.builder().id(50L).question("Lunch plan?").author(partner).build();
        PollOption opt1 = PollOption.builder().id(11L).text("Pizza").poll(poll).voteCount(3).build();
        PollOption opt2 = PollOption.builder().id(12L).text("Burger").poll(poll).voteCount(2).build();

        when(pollRepository.findById(50L)).thenReturn(Optional.of(poll));
        when(pollOptionRepository.findByPollIdOrderByIdAsc(50L)).thenReturn(List.of(opt1, opt2));

        PollVote myVote = PollVote.builder().id(99L).poll(poll).option(opt1).user(me).build();
        when(pollVoteRepository.findByPollIdAndUserId(50L, 1L)).thenReturn(Optional.of(myVote));

        ResponseEntity<?> response = pollController.getPoll(50L);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        Map<?, ?> body = (Map<?, ?>) response.getBody();
        assertNotNull(body);
        assertEquals(50L, body.get("id"));
        assertEquals(5, body.get("totalVotes"));
        assertEquals(true, body.get("hasVoted"));
        assertEquals(11L, body.get("votedOptionId"));
    }

    @Test
    void testVoteOnPoll_FirstVoteAndSwitchVote() {
        Poll poll = Poll.builder().id(60L).question("Favorite color?").author(me).build();
        PollOption optRed = PollOption.builder().id(101L).text("Red").poll(poll).voteCount(0).build();
        PollOption optBlue = PollOption.builder().id(102L).text("Blue").poll(poll).voteCount(0).build();

        when(pollRepository.findById(60L)).thenReturn(Optional.of(poll));
        when(pollOptionRepository.findById(101L)).thenReturn(Optional.of(optRed));
        when(pollOptionRepository.findById(102L)).thenReturn(Optional.of(optBlue));
        when(pollVoteRepository.findByPollIdAndUserId(60L, 1L)).thenReturn(Optional.empty());

        // 1. Cast first vote on Red
        ResponseEntity<?> resp1 = pollController.voteOnPoll(60L, 101L);
        assertEquals(HttpStatus.OK, resp1.getStatusCode());
        assertEquals(1, optRed.getVoteCount());
        verify(pollVoteRepository, times(1)).save(any(PollVote.class));

        // 2. Mock that user now has voted for Red
        PollVote existingVote = PollVote.builder().id(1L).poll(poll).option(optRed).user(me).build();
        when(pollVoteRepository.findByPollIdAndUserId(60L, 1L)).thenReturn(Optional.of(existingVote));

        // 3. Switch vote from Red to Blue
        ResponseEntity<?> resp2 = pollController.voteOnPoll(60L, 102L);
        assertEquals(HttpStatus.OK, resp2.getStatusCode());
        assertEquals(0, optRed.getVoteCount());
        assertEquals(1, optBlue.getVoteCount());
        assertEquals(optBlue, existingVote.getOption());
    }

    @Test
    void testRejectRevealRequestInsertsSystemMessageAndBroadcasts() {
        when(dmRepository.save(any(DirectMessage.class))).thenAnswer(inv -> {
            DirectMessage dm = inv.getArgument(0);
            return DirectMessage.builder()
                    .id(555L)
                    .sender(dm.getSender())
                    .receiver(dm.getReceiver())
                    .content(dm.getContent())
                    .messageType(dm.getMessageType())
                    .chatMode(dm.getChatMode())
                    .build();
        });

        ResponseEntity<?> response = directMessageController.rejectReveal(2L);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        // Verify DM saved with SYSTEM type and content
        ArgumentCaptor<DirectMessage> dmCaptor = ArgumentCaptor.forClass(DirectMessage.class);
        verify(dmRepository).save(dmCaptor.capture());
        DirectMessage saved = dmCaptor.getValue();
        assertEquals("SYSTEM", saved.getMessageType());
        assertEquals("Identity reveal request was declined.", saved.getContent());
        assertEquals("GHOST", saved.getChatMode());
        assertEquals(1L, saved.getSender().getId());
        assertEquals(2L, saved.getReceiver().getId());

        // Verify WebSocket broadcasts sent to both parties
        verify(messagingTemplate).convertAndSend(eq("/topic/user/2"), any(ChatResponsePayload.class));
        verify(messagingTemplate).convertAndSend(eq("/topic/user/1"), any(ChatResponsePayload.class));
    }

    @Test
    void testVoteOnPoll_BroadcastsAndNotifiesAuthorWithGhostNameOnly() {
        MessageRepository mockMsgRepo = mock(MessageRepository.class);
        NotificationService mockNotif = mock(NotificationService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(pollController, "messageRepository", mockMsgRepo);
        org.springframework.test.util.ReflectionTestUtils.setField(pollController, "messagingTemplate", messagingTemplate);
        org.springframework.test.util.ReflectionTestUtils.setField(pollController, "notificationService", mockNotif);

        Section section = Section.builder().id(9L).name("CSD-2022-A").build();
        College college = College.builder().id(3L).name("Canara").build();
        Poll poll = Poll.builder().id(77L).question("Canteen meetup?").author(partner).build();
        PollOption opt1 = PollOption.builder().id(201L).text("Yes").poll(poll).voteCount(0).build();
        Message pollMsg = Message.builder()
                .id(300L)
                .content("[POLL]{\"pollId\":77}")
                .destinationSection(section)
                .college(college)
                .build();

        when(pollRepository.findById(77L)).thenReturn(Optional.of(poll));
        when(pollOptionRepository.findById(201L)).thenReturn(Optional.of(opt1));
        when(pollOptionRepository.findByPollIdOrderByIdAsc(77L)).thenReturn(List.of(opt1));
        when(pollVoteRepository.findByPollIdAndUserId(77L, 1L)).thenReturn(Optional.empty());
        when(mockMsgRepo.findPollMessages(77L)).thenReturn(List.of(pollMsg));

        ResponseEntity<?> resp = pollController.voteOnPoll(77L, 201L);
        assertEquals(HttpStatus.OK, resp.getStatusCode());

        // Live WebSocket broadcast to section
        verify(messagingTemplate).convertAndSend(eq("/topic/section/9"), any(Object.class));
        // Notification uses me.getGhostName() ONLY (never realName)
        verify(mockNotif).notifyPollVote(
                eq(2L),
                eq(1L),
                eq(me.getGhostName()),
                eq("Canteen meetup?"),
                eq("Yes"),
                eq(9L),
                eq("CSD-2022-A"),
                eq(3L)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void testGetPollVotes_ExposesGhostIdentitiesOnlyAndMarksMe() {
        Poll poll = Poll.builder().id(88L).question("Trip spot?").author(me).build();
        PollOption opt1 = PollOption.builder().id(301L).text("Madikeri").poll(poll).voteCount(2).build();
        PollOption opt2 = PollOption.builder().id(302L).text("Coorg").poll(poll).voteCount(0).build();

        PollVote v1 = PollVote.builder().id(1L).poll(poll).option(opt1).user(me).build();
        PollVote v2 = PollVote.builder().id(2L).poll(poll).option(opt1).user(partner).build();

        when(pollRepository.findById(88L)).thenReturn(Optional.of(poll));
        when(pollOptionRepository.findByPollIdOrderByIdAsc(88L)).thenReturn(List.of(opt1, opt2));
        when(pollVoteRepository.findByPollIdOrderByIdAsc(88L)).thenReturn(List.of(v1, v2));

        ResponseEntity<?> resp = pollController.getPollVotes(88L);
        assertEquals(HttpStatus.OK, resp.getStatusCode());

        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        assertNotNull(body);
        assertEquals(2, body.get("totalVotes"));

        List<Map<String, Object>> opts = (List<Map<String, Object>>) body.get("options");
        assertEquals(2, opts.size());

        List<Map<String, Object>> opt1Voters = (List<Map<String, Object>>) opts.get(0).get("voters");
        assertEquals(2, opt1Voters.size());

        Map<String, Object> firstVoter = opt1Voters.get(0);
        assertEquals(true, firstVoter.get("isMe"));
        assertEquals("PhantomMe", firstVoter.get("ghostName"));
        assertFalse(firstVoter.containsKey("realName"));
        assertFalse(firstVoter.containsKey("profileImageUrl"));

        Map<String, Object> secondVoter = opt1Voters.get(1);
        assertEquals(false, secondVoter.get("isMe"));
        assertEquals("ShadowPartner", secondVoter.get("ghostName"));
        assertFalse(secondVoter.containsKey("realName"));
        assertFalse(secondVoter.containsKey("email"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testVoteOnPoll_SameOptionTogglesOffVote() {
        Poll poll = Poll.builder().id(89L).question("Snack time?").author(partner).build();
        PollOption opt1 = PollOption.builder().id(401L).text("Coffee").poll(poll).voteCount(1).build();
        PollVote existing = PollVote.builder().id(10L).poll(poll).option(opt1).user(me).build();

        when(pollRepository.findById(89L)).thenReturn(Optional.of(poll));
        when(pollOptionRepository.findById(401L)).thenReturn(Optional.of(opt1));
        when(pollVoteRepository.findByPollIdAndUserId(89L, 1L)).thenReturn(Optional.of(existing));
        when(pollOptionRepository.findByPollIdOrderByIdAsc(89L)).thenReturn(List.of(opt1));
        when(pollVoteRepository.findByPollIdOrderByIdAsc(89L)).thenReturn(List.of());

        ResponseEntity<?> resp = pollController.voteOnPoll(89L, 401L);
        assertEquals(HttpStatus.OK, resp.getStatusCode());

        verify(pollVoteRepository).delete(existing);
        assertEquals(0, opt1.getVoteCount());

        Map<String, Object> body = (Map<String, Object>) resp.getBody();
        assertNotNull(body);
        assertEquals("Vote removed", body.get("message"));
        assertEquals(0, body.get("totalVotes"));
        assertEquals(false, body.get("hasVoted"));
    }

    @Test
    void testGhostPostCommentLike_UsesGhostNameForPostAuthorAndRealNameForOthers() {
        var notifRepo = mock(AppNotificationRepository.class);
        var postRepo = mock(PostRepository.class);
        var svc = new NotificationService(notifRepo, userRepository, messagingTemplate);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "postRepository", postRepo);

        // me (id=1, GhostName="PhantomMe", RealName="Me Real") posted anonymously (no [DIRECT prefix).
        // partner (id=2) commented on post 500.
        Post ghostPost = Post.builder().id(500L).author(me).content("Secret confession").build();
        User thirdUser = User.builder()
                .id(3L)
                .email("third@college.edu")
                .realName("Third Person")
                .ghostName("ThirdGhost")
                .isAdmin(false)
                .build();

        when(postRepo.findById(500L)).thenReturn(Optional.of(ghostPost));
        when(userRepository.findById(2L)).thenReturn(Optional.of(partner));
        when(userRepository.findByIdWithSectionAndCollege(1L)).thenReturn(Optional.of(me));
        when(userRepository.findByIdWithSectionAndCollege(3L)).thenReturn(Optional.of(thirdUser));

        // 1. Ghost post author (me, id=1) likes partner's comment -> notification MUST show Ghost Name, NOT Real Name
        svc.notifyCommentLike(500L, 600L, 2L, 1L, "Nice!");
        verify(notifRepo, times(1)).saveAll(anyList());
        verify(notifRepo, times(0)).save(any());
        // Assert via actorName passed to messagingTemplate / AppNotification
        ArgumentCaptor<Object> payloadCap = ArgumentCaptor.forClass(Object.class);
        verify(messagingTemplate, atLeastOnce()).convertAndSend(eq("/topic/user/2/notifications"), payloadCap.capture());
        String firstJson = payloadCap.getValue().toString();
        assertTrue(firstJson.contains("PhantomMe"));
        assertFalse(firstJson.contains("Me Real"));

        // 2. Third person (id=3) likes partner's comment -> shows Third Person's Real Name
        svc.notifyCommentLike(500L, 600L, 2L, 3L, "Nice!");
        verify(messagingTemplate, times(2)).convertAndSend(eq("/topic/user/2/notifications"), payloadCap.capture());
        String secondJson = payloadCap.getValue().toString();
        assertTrue(secondJson.contains("Third Person"));
        assertFalse(secondJson.contains("ThirdGhost"));
    }
}
