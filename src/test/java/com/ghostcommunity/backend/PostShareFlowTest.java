package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.FeedController;
import com.ghostcommunity.backend.controller.MessageController;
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

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PostShareFlowTest {

    @Mock
    private PostRepository postRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private SectionRepository sectionRepository;

    @Mock
    private MessageRepository messageRepository;

    @Mock
    private SectionReadRepository sectionReadRepository;

    @Mock
    private MessageReactionRepository messageReactionRepository;

    @Mock
    private PostLikeRepository postLikeRepository;

    @Mock
    private CommentRepository commentRepository;

    @Mock
    private CommentLikeRepository commentLikeRepository;

    @Mock
    private SavedPostRepository savedPostRepository;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Mock
    private NotificationService notificationService;

    @Mock
    private ReportRepository reportRepository;

    @Mock
    private Authentication authentication;

    @Mock
    private SecurityContext securityContext;

    @InjectMocks
    private FeedController feedController;

    @InjectMocks
    private MessageController messageController;

    private College testCollege;
    private Section testSection;
    private User authorA;
    private User sharerB;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);

        testCollege = College.builder().id(1L).name("Test College").build();
        testSection = Section.builder().id(10L).name("CIV-1").college(testCollege).build();

        authorA = User.builder()
                .id(101L)
                .realName("Alice")
                .ghostName("GhostAlice")
                .college(testCollege)
                .primarySection(testSection)
                .build();

        sharerB = User.builder()
                .id(102L)
                .realName("Bob")
                .ghostName("GhostBob")
                .email("bob.student@college.edu")
                .college(testCollege)
                .primarySection(testSection)
                .build();

        UserDetailsImpl userDetails = UserDetailsImpl.build(sharerB);

        when(securityContext.getAuthentication()).thenReturn(authentication);
        when(authentication.getPrincipal()).thenReturn(userDetails);
        SecurityContextHolder.setContext(securityContext);

        when(userRepository.findById(102L)).thenReturn(Optional.of(sharerB));
        when(userRepository.findByIdWithSectionAndCollege(102L)).thenReturn(Optional.of(sharerB));
        when(sectionRepository.findById(10L)).thenReturn(Optional.of(testSection));
        org.springframework.test.util.ReflectionTestUtils.setField(
                feedController, "notificationService", notificationService);
    }

    @Test
    void testDirectPostSharedByDirectShowsRealName() {
        Post post = Post.builder()
                .id(1L)
                .author(authorA)
                .college(testCollege)
                .content("[DIRECT|Alice] Excited about tomorrow's campus event!")
                .build();

        when(postRepository.findById(1L)).thenReturn(Optional.of(post));
        when(messageRepository.save(any(Message.class))).thenAnswer(invocation -> {
            Message m = invocation.getArgument(0);
            m.setId(501L);
            return m;
        });

        Map<String, Object> shareReq = new HashMap<>();
        shareReq.put("sectionId", 10L);
        shareReq.put("asDirect", true);
        shareReq.put("chatMode", "DIRECT");
        shareReq.put("sharedByName", "Bob");

        ResponseEntity<?> response = feedController.sharePost(1L, shareReq);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(messageCaptor.capture());
        Message saved = messageCaptor.getValue();

        assertNotNull(saved);
        assertEquals("POST_SHARE", saved.getMessageType());
        assertTrue(saved.getContent().contains("\"sharedByDirect\":true"));
        assertTrue(saved.getContent().contains("\"sharedByName\":\"Bob\""));
        assertTrue(saved.getContent().contains("\"authorName\":\"Alice\""));
        assertTrue(saved.getContent().contains("\"isDirect\":true"));
        assertFalse(saved.getContent().contains("⚠️ ADMIN"));
        verify(notificationService, times(1)).notifySectionChatMessage(
                eq(1L),
                eq(10L),
                eq("CIV-1"),
                eq(102L),
                eq("Bob"),
                eq(saved.getContent()),
                eq("POST_SHARE"));
        assertFalse(saved.getContent().contains("GhostBob"));
    }

    @Test
    void testDirectShareWhenSharerRealNameIsStudentFallsBackToEmailPrefix() {
        sharerB.setRealName("Student");

        Post post = Post.builder()
                .id(2L)
                .author(authorA)
                .college(testCollege)
                .content("[DIRECT|Alice] Event update")
                .build();

        when(postRepository.findById(2L)).thenReturn(Optional.of(post));
        when(messageRepository.save(any(Message.class))).thenAnswer(invocation -> {
            Message m = invocation.getArgument(0);
            m.setId(502L);
            return m;
        });

        Map<String, Object> shareReq = new HashMap<>();
        shareReq.put("sectionId", 10L);
        shareReq.put("asDirect", true);
        shareReq.put("chatMode", "DIRECT");
        shareReq.put("sharedByName", "Student"); // Even if client sent Student

        ResponseEntity<?> response = feedController.sharePost(2L, shareReq);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(messageCaptor.capture());
        Message saved = messageCaptor.getValue();

        // bob.student@college.edu -> Bob.student
        assertTrue(saved.getContent().contains("\"sharedByDirect\":true"));
        assertTrue(saved.getContent().contains("\"sharedByName\":\"Bob.student\""));
        assertFalse(saved.getContent().contains("GhostBob"));
    }

    @Test
    void testGhostShareUsesGhostName() {
        Post post = Post.builder()
                .id(3L)
                .author(authorA)
                .college(testCollege)
                .content("Anonymous post by author")
                .build();

        when(postRepository.findById(3L)).thenReturn(Optional.of(post));
        when(messageRepository.save(any(Message.class))).thenAnswer(invocation -> {
            Message m = invocation.getArgument(0);
            m.setId(503L);
            return m;
        });

        Map<String, Object> shareReq = new HashMap<>();
        shareReq.put("sectionId", 10L);
        shareReq.put("asDirect", false);
        shareReq.put("chatMode", "GHOST");
        shareReq.put("sharedByName", "GhostBob");

        ResponseEntity<?> response = feedController.sharePost(3L, shareReq);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(messageCaptor.capture());
        Message saved = messageCaptor.getValue();

        assertTrue(saved.getContent().contains("\"sharedByDirect\":false"));
        assertTrue(saved.getContent().contains("\"sharedByName\":\"GhostBob\""));
        assertTrue(saved.getContent().contains("\"authorName\":\"GhostAlice\""));
    }

    @Test
    void testAdOrSpotlightPostAlwaysUsesCampusSpotlight() {
        Post adPost = Post.builder()
                .id(4L)
                .author(authorA)
                .college(testCollege)
                .content("Campus Tech Fest Announcement")
                .actionUrl("https://college.edu/fest")
                .mediaType("AD")
                .build();

        when(postRepository.findById(4L)).thenReturn(Optional.of(adPost));
        when(messageRepository.save(any(Message.class))).thenAnswer(invocation -> {
            Message m = invocation.getArgument(0);
            m.setId(504L);
            return m;
        });

        Map<String, Object> shareReq = new HashMap<>();
        shareReq.put("sectionId", 10L);
        shareReq.put("asDirect", true);
        shareReq.put("chatMode", "DIRECT");
        shareReq.put("sharedByName", "Bob");

        ResponseEntity<?> response = feedController.sharePost(4L, shareReq);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(messageCaptor.capture());
        Message saved = messageCaptor.getValue();

        assertTrue(saved.getContent().contains("\"authorName\":\"Campus Spotlight\""));
        assertTrue(saved.getContent().contains("\"isPinned\":true"));
    }

    @Test
    void testGetSectionHistoryReturnsCorrectIsMeAndSharerName() {
        String directShareContent = "[POST_SHARE]{\"postId\":1,\"authorName\":\"Alice\",\"imageUrl\":\"\",\"videoUrl\":\"\",\"mediaType\":\"NONE\",\"caption\":\"Hello\",\"isPinned\":false,\"sharedByDirect\":true,\"sharedByName\":\"Bob\"}";
        Message msgByBob = Message.builder()
                .id(1001L)
                .author(sharerB)
                .college(testCollege)
                .destinationSection(testSection)
                .content(directShareContent)
                .messageType("POST_SHARE")
                .createdAt(LocalDateTime.now())
                .build();

        when(messageRepository.findByDestinationSectionIdOrderByCreatedAtAsc(10L))
                .thenReturn(List.of(msgByBob));
        when(messageReactionRepository.countReactionsBySectionId(10L))
                .thenReturn(Collections.emptyList());

        // When Bob views history
        ResponseEntity<?> responseForBob = messageController.getSectionHistory(10L);
        assertEquals(HttpStatus.OK, responseForBob.getStatusCode());
        List<ChatResponsePayload> historyForBob = (List<ChatResponsePayload>) responseForBob.getBody();
        assertNotNull(historyForBob);
        assertEquals(1, historyForBob.size());
        assertTrue(historyForBob.get(0).getIsMe());
        assertEquals("Bob", historyForBob.get(0).getGhostName());

        // When Alice views history
        UserDetailsImpl aliceDetails = UserDetailsImpl.build(authorA);
        when(authentication.getPrincipal()).thenReturn(aliceDetails);
        when(userRepository.findById(101L)).thenReturn(Optional.of(authorA));

        ResponseEntity<?> responseForAlice = messageController.getSectionHistory(10L);
        assertEquals(HttpStatus.OK, responseForAlice.getStatusCode());
        List<ChatResponsePayload> historyForAlice = (List<ChatResponsePayload>) responseForAlice.getBody();
        assertNotNull(historyForAlice);
        assertEquals(1, historyForAlice.size());
        assertFalse(historyForAlice.get(0).getIsMe()); // Not Alice's message
        assertEquals("Bob", historyForAlice.get(0).getGhostName()); // Sharer name is Bob
    }

    @Test
    void testAdminPostSharedAlwaysUsesCampusSpotlight() {
        User adminUser = User.builder()
                .id(999L)
                .realName("Chirag")
                .ghostName("hirag")
                .isAdmin(true)
                .college(testCollege)
                .primarySection(testSection)
                .gender("FEMALE")
                .build();

        Post adminPost = Post.builder()
                .id(55L)
                .author(adminUser)
                .college(testCollege)
                .content("Special Promotional Fest Announcement")
                .mediaType("VIDEO")
                .videoUrl("https://cloudinary.com/video.mp4")
                .isPinned(true)
                .build();

        when(postRepository.findById(55L)).thenReturn(Optional.of(adminPost));
        when(messageRepository.save(any(Message.class))).thenAnswer(invocation -> {
            Message m = invocation.getArgument(0);
            m.setId(555L);
            return m;
        });

        Map<String, Object> shareReq = new HashMap<>();
        shareReq.put("sectionId", 10L);
        shareReq.put("asDirect", false);
        shareReq.put("chatMode", "GHOST");
        shareReq.put("sharedByName", "GhostBob");

        ResponseEntity<?> response = feedController.sharePost(55L, shareReq);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        ArgumentCaptor<Message> messageCaptor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(messageCaptor.capture());
        Message saved = messageCaptor.getValue();

        assertTrue(saved.getContent().contains("\"authorName\":\"Campus Spotlight\""));
        assertTrue(saved.getContent().contains("\"isPinned\":true"));
        assertFalse(saved.getContent().contains("hirag"));
    }

    @Test
    void testAdminUserPostsThroughDirect_UsesRealNameNotCampusSpotlight() {
        User adminUser = User.builder()
                .id(999L)
                .realName("Chirag")
                .ghostName("PhantomChirag")
                .profileImageUrl("https://example.com/chirag.jpg")
                .isAdmin(true)
                .college(testCollege)
                .primarySection(testSection)
                .build();

        Post directPost = Post.builder()
                .id(66L)
                .author(adminUser)
                .college(testCollege)
                .content("[DIRECT|Chirag] My personal project photo")
                .imageUrl("https://example.com/photo.jpg")
                .mediaType("IMAGE")
                .isPinned(false)
                .build();

        Map<String, Object> mapped = feedController.formatPostMap(directPost, adminUser);
        assertEquals("Chirag", mapped.get("authorRealName"));
        assertEquals("https://example.com/chirag.jpg", mapped.get("authorProfileImageUrl"));
        assertEquals(false, mapped.get("isPinned"));
        assertEquals(false, mapped.get("isAdminPost"));
    }

    @Test
    void testAdminUserPostsThroughGhost_UsesGhostNameNotCampusSpotlight() {
        User adminUser = User.builder()
                .id(999L)
                .realName("Chirag")
                .ghostName("PhantomChirag")
                .isAdmin(true)
                .college(testCollege)
                .primarySection(testSection)
                .build();

        Post ghostPost = Post.builder()
                .id(67L)
                .author(adminUser)
                .college(testCollege)
                .content("Casual campus thought")
                .mediaType("NONE")
                .isPinned(false)
                .build();

        Map<String, Object> mapped = feedController.formatPostMap(ghostPost, adminUser);
        assertEquals("PhantomChirag", mapped.get("authorGhostName"));
        assertNotEquals("Campus Spotlight", mapped.get("authorGhostName"));
        assertNotEquals("⚠️ ADMIN", mapped.get("authorGhostName"));
        assertEquals(false, mapped.get("isPinned"));
        assertEquals(false, mapped.get("isAdminPost"));
    }

    @Test
    void testSectionHistoryForAdminMessageReturnsCampusAdminAndSystem() {
        User adminUser = User.builder()
                .id(999L)
                .realName("Chirag")
                .ghostName("hirag")
                .isAdmin(true)
                .college(testCollege)
                .primarySection(testSection)
                .gender("FEMALE")
                .build();

        Message adminMsg = Message.builder()
                .id(2001L)
                .author(adminUser)
                .college(testCollege)
                .destinationSection(testSection)
                .content("Official Announcement from Admin")
                .messageType("TEXT")
                .createdAt(LocalDateTime.now())
                .build();

        when(messageRepository.findByDestinationSectionIdOrderByCreatedAtAsc(10L))
                .thenReturn(List.of(adminMsg));
        when(messageReactionRepository.countReactionsBySectionId(10L))
                .thenReturn(Collections.emptyList());

        ResponseEntity<?> response = messageController.getSectionHistory(10L);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        List<ChatResponsePayload> history = (List<ChatResponsePayload>) response.getBody();
        assertNotNull(history);
        assertEquals(1, history.size());
        ChatResponsePayload item = history.get(0);

        assertEquals("Campus Admin", item.getGhostName());
        assertEquals("System", item.getPrimarySection());
        assertNull(item.getGender());
        assertTrue(item.getIsAdmin());
        assertFalse(item.getGhostName().equals("hirag"));
    }

    @Test
    void testDeletePost_ByAuthor_InvalidatesSharedMessagesInSectionsAndDMs() {
        UserDetailsImpl userDetails = UserDetailsImpl.build(authorA);
        when(authentication.getPrincipal()).thenReturn(userDetails);
        when(userRepository.findById(authorA.getId())).thenReturn(Optional.of(authorA));
        when(userRepository.findByIdWithSectionAndCollege(authorA.getId())).thenReturn(Optional.of(authorA));

        Post post = Post.builder()
                .id(999L)
                .author(authorA)
                .content("My Graduation Post")
                .college(testCollege)
                .build();
        when(postRepository.findById(999L)).thenReturn(Optional.of(post));
        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), any(), any()))
                .thenReturn(List.of(10L));

        ResponseEntity<?> response = feedController.deletePost(999L);
        assertEquals(HttpStatus.OK, response.getStatusCode());

        verify(commentRepository).deleteByPostId(999L);
        verify(commentLikeRepository).deleteByPostId(999L);
        verify(postLikeRepository).deleteByPostId(999L);
        verify(savedPostRepository).deleteByPostId(999L);
        verify(postRepository).delete(post);

        // Verify shared messages in both messages and direct_messages tables are invalidated
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object> argCaptor = ArgumentCaptor.forClass(Object.class);

        verify(jdbcTemplate, atLeast(2)).update(sqlCaptor.capture(), argCaptor.capture(), any(), any());
        assertTrue(sqlCaptor.getAllValues().get(0).contains("UPDATE messages SET content = ?, message_type = 'POST_UNAVAILABLE'"));
        assertTrue(sqlCaptor.getAllValues().get(1).contains("UPDATE direct_messages SET content = ?, message_type = 'POST_UNAVAILABLE'"));

        String payload = (String) argCaptor.getAllValues().get(0);
        assertTrue(payload.startsWith("[POST_UNAVAILABLE]"));
        assertTrue(payload.contains("\"postId\":999"));
        assertTrue(payload.contains("This post is unavailable because it has been deleted."));

        // Verify WebSocket notification sent to affected section
        verify(messagingTemplate).convertAndSend(eq("/topic/section/10"), any(Object.class));
    }

    @Test
    void testDeletePost_ByUnauthorizedUser_ReturnsForbidden() {
        // Logged in as sharerB (not author)
        UserDetailsImpl userDetails = UserDetailsImpl.build(sharerB);
        when(authentication.getPrincipal()).thenReturn(userDetails);
        when(userRepository.findById(sharerB.getId())).thenReturn(Optional.of(sharerB));

        Post post = Post.builder()
                .id(888L)
                .author(authorA)
                .content("Alice's Secret Post")
                .college(testCollege)
                .build();
        when(postRepository.findById(888L)).thenReturn(Optional.of(post));

        ResponseEntity<?> response = feedController.deletePost(888L);
        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        verify(postRepository, never()).delete(any());
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void createPost_allowsCaptionlessMediaPosts() {
        UserDetailsImpl userDetails = UserDetailsImpl.build(authorA);
        when(authentication.getPrincipal()).thenReturn(userDetails);
        when(userRepository.findByIdWithSectionAndCollege(authorA.getId())).thenReturn(Optional.of(authorA));

        ResponseEntity<?> emptyTextResp = feedController.createPost(Map.of("content", "   "));
        assertEquals(HttpStatus.BAD_REQUEST, emptyTextResp.getStatusCode());

        ResponseEntity<?> emptyDirectTextResp = feedController.createPost(Map.of("content", "[DIRECT|Alice]   "));
        assertEquals(HttpStatus.BAD_REQUEST, emptyDirectTextResp.getStatusCode());

        ResponseEntity<?> captionlessVideoResp = feedController.createPost(Map.of(
                "content", "",
                "videoUrl", "https://cdn.example.com/clip.mp4",
                "mediaType", "VIDEO"));
        assertEquals(HttpStatus.OK, captionlessVideoResp.getStatusCode());

        ResponseEntity<?> captionlessDirectPhotoResp = feedController.createPost(Map.of(
                "content", "[DIRECT|Alice]",
                "imageUrl", "https://cdn.example.com/pic.jpg",
                "mediaType", "IMAGE"));
        assertEquals(HttpStatus.OK, captionlessDirectPhotoResp.getStatusCode());

        verify(postRepository, times(2)).save(any(Post.class));
    }

    @Test
    void commentReplyAndCommentLike_notifyBothPostAuthorAndCommentAuthor() {
        User thirdUser = User.builder()
                .id(103L)
                .realName("Charlie")
                .ghostName("GhostCharlie")
                .email("charlie@college.edu")
                .college(testCollege)
                .primarySection(testSection)
                .build();

        Post post = Post.builder()
                .id(555L)
                .author(authorA)
                .content("My post")
                .college(testCollege)
                .build();

        Comment person1Comment = Comment.builder()
                .id(10L)
                .post(post)
                .author(sharerB)
                .content("Nice click!")
                .build();

        when(postRepository.findById(555L)).thenReturn(Optional.of(post));
        when(commentRepository.findById(10L)).thenReturn(Optional.of(person1Comment));

        // 1. Third user replies to Person 1's (sharerB) comment on authorA's post -> BOTH authorA & sharerB notified
        when(authentication.getPrincipal()).thenReturn(UserDetailsImpl.build(thirdUser));
        when(userRepository.findByIdWithSectionAndCollege(103L)).thenReturn(Optional.of(thirdUser));

        feedController.addComment(555L, Map.of("content", "[REPLY:10] Agreed!", "parentId", 10L));

        verify(notificationService, times(1)).notifyPostComment(
                555L, 101L, 103L, "[REPLY:10] Agreed!", "My post", null, false, false);
        verify(notificationService, times(1)).notifyCommentReply(
                555L, 102L, 103L, "[REPLY:10] Agreed!", "Nice click!");

        // 2. Post author (authorA) replies to Person 1's (sharerB) comment -> sharerB still notified
        when(authentication.getPrincipal()).thenReturn(UserDetailsImpl.build(authorA));
        when(userRepository.findByIdWithSectionAndCollege(101L)).thenReturn(Optional.of(authorA));

        feedController.addComment(555L, Map.of("content", "[REPLY:10] Thanks Bob!", "parentId", 10L));

        verify(notificationService, times(1)).notifyCommentReply(
                555L, 102L, 101L, "[REPLY:10] Thanks Bob!", "Nice click!");

        // 3. Post author likes Person 1's comment -> sharerB notified; unliking does NOT notify
        when(commentLikeRepository.findByCommentIdAndUserId(10L, 101L)).thenReturn(Optional.empty());
        feedController.toggleCommentLike(10L);
        verify(notificationService, times(1)).notifyCommentLike(
                555L, 10L, 102L, 101L, "Nice click!");

        CommentLike existing = CommentLike.builder().id(99L).comment(person1Comment).user(authorA).build();
        when(commentLikeRepository.findByCommentIdAndUserId(10L, 101L)).thenReturn(Optional.of(existing));
        feedController.toggleCommentLike(10L);
        verify(notificationService, times(1)).notifyCommentLike(
                any(), any(), any(), any(), any());
    }

    @Test
    void testDeleteComment_CascadesRepliesAndEnforcesAuthorization() {
        Post post = Post.builder().id(700L).author(authorA).content("Campus post").college(testCollege).build();
        Comment parent = Comment.builder().id(50L).post(post).author(sharerB).content("Parent comment").build();
        Comment reply = Comment.builder().id(51L).post(post).author(authorA).parentComment(parent).content("[REPLY:50] Reply").build();

        User outsider = User.builder().id(999L).ghostName("Outsider").email("out@college.edu").build();
        when(commentRepository.findById(50L)).thenReturn(Optional.of(parent));
        when(commentRepository.findByParentCommentId(50L)).thenReturn(List.of(reply));
        when(commentRepository.findByParentCommentId(51L)).thenReturn(List.of());
        when(commentRepository.countByPostId(700L)).thenReturn(0);

        // Unauthorized third user cannot delete
        when(authentication.getPrincipal()).thenReturn(UserDetailsImpl.build(outsider));
        when(userRepository.findByIdWithSectionAndCollege(999L)).thenReturn(Optional.of(outsider));
        ResponseEntity<?> forbidden = feedController.deleteComment(50L);
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());
        verify(commentRepository, never()).deleteById(any());

        // Comment author can delete -> deletes reply + parent + comment likes
        when(authentication.getPrincipal()).thenReturn(UserDetailsImpl.build(sharerB));
        when(userRepository.findByIdWithSectionAndCollege(102L)).thenReturn(Optional.of(sharerB));
        ResponseEntity<?> ok = feedController.deleteComment(50L);
        assertEquals(HttpStatus.OK, ok.getStatusCode());

        verify(commentLikeRepository).deleteByCommentIdIn(List.of(50L, 51L));
        verify(commentRepository).deleteById(51L);
        verify(commentRepository).deleteById(50L);
        Map<?, ?> body = (Map<?, ?>) ok.getBody();
        assertNotNull(body);
        assertEquals(true, body.get("deleted"));
        assertEquals(0, body.get("commentsCount"));
    }

    @Test
    void testGetComments_SetsIsMineWithoutLeakingGhostAuthorId() {
        Post post = Post.builder().id(701L).author(authorA).content("Post").college(testCollege).build();
        Comment ghostComment = Comment.builder().id(61L).post(post).author(sharerB).content("Ghost reply").build();

        when(authentication.getPrincipal()).thenReturn(UserDetailsImpl.build(sharerB));
        when(userRepository.findByIdWithSectionAndCollege(102L)).thenReturn(Optional.of(sharerB));
        when(commentRepository.findByPostIdOrderByCreatedAtAsc(701L)).thenReturn(List.of(ghostComment));

        ResponseEntity<?> resp = feedController.getComments(701L);
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        List<?> rows = (List<?>) resp.getBody();
        assertNotNull(rows);
        Map<?, ?> row = (Map<?, ?>) rows.get(0);
        assertEquals(true, row.get("isMine"));
        assertEquals(true, row.get("canDelete"));
        assertFalse(row.containsKey("authorId"));
    }

    @Test
    void testGetMessageSeenBy_ReturnsGhostNamesOnlyAndNeverLeaksRealName() {
        UserDetailsImpl aliceDetails = UserDetailsImpl.build(authorA);
        when(authentication.getPrincipal()).thenReturn(aliceDetails);
        when(userRepository.findByIdWithSectionAndCollege(authorA.getId())).thenReturn(Optional.of(authorA));
        when(sectionRepository.findById(10L)).thenReturn(Optional.of(testSection));

        Message msg = Message.builder()
                .id(321L)
                .author(authorA)
                .college(testCollege)
                .destinationSection(testSection)
                .content("Hello community!")
                .messageType("TEXT")
                .build();
        when(messageRepository.findById(321L)).thenReturn(Optional.of(msg));

        sharerB.setRealName("Bob Real Secret");
        sharerB.setGhostName("ShadowBob");
        SectionRead bobRead = SectionRead.builder()
                .user(sharerB)
                .section(testSection)
                .lastReadMessageId(325L)
                .lastReadCount(10L)
                .updatedAt(java.time.LocalDateTime.now())
                .build();
        when(sectionReadRepository.findViewersForMessage(10L, authorA.getId(), 321L))
                .thenReturn(List.of(bobRead));

        ResponseEntity<?> resp = messageController.getMessageSeenBy(10L, 321L);
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        Map<?, ?> body = (Map<?, ?>) resp.getBody();
        assertNotNull(body);
        assertEquals(1, body.get("seenCount"));
        List<?> viewers = (List<?>) body.get("viewers");
        assertNotNull(viewers);
        assertEquals(1, viewers.size());
        Map<?, ?> viewer = (Map<?, ?>) viewers.get(0);
        assertEquals("ShadowBob", viewer.get("ghostName"));
        assertFalse(viewer.toString().contains("Bob Real Secret"));
        assertFalse(viewer.containsKey("realName"));
    }

    @Test
    void testDeleteCommunitySharedPostMessage_CleansReactionsAndReportsBeforeDelete() {
        org.springframework.test.util.ReflectionTestUtils.setField(messageController, "reportRepository", reportRepository);
        Message sharedMsg = Message.builder()
                .id(450L)
                .author(sharerB)
                .college(testCollege)
                .destinationSection(testSection)
                .messageType("POST_SHARE")
                .content("[POST_SHARE]{\"postId\":62}")
                .build();
        when(userRepository.findById(sharerB.getId())).thenReturn(Optional.of(sharerB));
        when(messageRepository.findById(450L)).thenReturn(Optional.of(sharedMsg));

        ResponseEntity<?> resp = messageController.deleteMessage(450L);
        assertEquals(HttpStatus.OK, resp.getStatusCode());

        var order = inOrder(messageReactionRepository, reportRepository, messageRepository);
        order.verify(messageReactionRepository).deleteByMessageId(450L);
        order.verify(reportRepository).detachReportsForMessage(450L);
        order.verify(messageRepository).delete(sharedMsg);
    }
}
