package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.AdminController;
import com.ghostcommunity.backend.controller.ModerationController;
import com.ghostcommunity.backend.model.*;
import com.ghostcommunity.backend.repository.*;
import com.ghostcommunity.backend.security.JwtUtils;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReportModerationTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private MessageRepository messageRepository;

    @Mock
    private DirectMessageRepository directMessageRepository;

    @Mock
    private PostRepository postRepository;

    @Mock
    private ReportRepository reportRepository;

    @Mock
    private BlockRepository blockRepository;

    @Mock
    private CollegeRepository collegeRepository;

    @Mock
    private CollegeChipRepository collegeChipRepository;

    @Mock
    private SectionRepository sectionRepository;

    @Mock
    private SectionReadRepository sectionReadRepository;

    @Mock
    private MessageReactionRepository messageReactionRepository;

    @Mock
    private CollegeRequestRepository collegeRequestRepository;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private JwtUtils jwtUtils;

    @Mock
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private ModerationController moderationController;
    private AdminController adminController;

    private User reporter;
    private User reportedUser;
    private College testCollege;
    private Section testSection;

    @BeforeEach
    void setUp() {
        moderationController = new ModerationController(
                userRepository,
                messageRepository,
                directMessageRepository,
                postRepository,
                reportRepository,
                blockRepository
        );

        adminController = new AdminController(
                userRepository,
                reportRepository,
                messageRepository,
                directMessageRepository,
                collegeRepository,
                collegeChipRepository,
                sectionRepository,
                sectionReadRepository,
                messageReactionRepository,
                postRepository,
                collegeRequestRepository,
                messagingTemplate,
                jwtUtils,
                jdbcTemplate
        );

        testCollege = College.builder().id(1L).name("Test University").build();
        testSection = Section.builder().id(10L).name("CSD-A").college(testCollege).build();

        reporter = User.builder()
                .id(1L)
                .realName("Alice Reporter")
                .ghostName("GhostAlice")
                .email("alice@campus.edu")
                .passwordHash("hashedpwd")
                .college(testCollege)
                .primarySection(testSection)
                .isAdmin(true)
                .status(UserStatus.ACTIVE)
                .build();

        reportedUser = User.builder()
                .id(2L)
                .realName("Bob Offender")
                .ghostName("GhostBob")
                .email("bob@campus.edu")
                .passwordHash("hashedpwd")
                .college(testCollege)
                .primarySection(testSection)
                .isAdmin(false)
                .status(UserStatus.ACTIVE)
                .build();

        // Setup default mock for reportRepository.save to set ID
        lenient().when(reportRepository.save(any(Report.class))).thenAnswer(invocation -> {
            Report r = invocation.getArgument(0);
            if (r.getId() == null) {
                r.setId(99L);
            }
            return r;
        });

        // Setup Security Context with reporter as authenticated principal
        UserDetailsImpl userDetails = UserDetailsImpl.build(reporter);
        UsernamePasswordAuthenticationToken auth =
                new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
    }

    @Test
    void testReportCommunityMessage_Success() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Message message = Message.builder()
                .id(100L)
                .author(reportedUser)
                .college(testCollege)
                .destinationSection(testSection)
                .content("Inappropriate message content")
                .messageType("TEXT")
                .build();
        when(messageRepository.findById(100L)).thenReturn(Optional.of(message));

        Map<String, Object> payload = new HashMap<>();
        payload.put("messageId", 100);
        payload.put("chatType", "COMMUNITY");
        payload.put("reason", "Harassment / Bullying");

        ResponseEntity<?> response = moderationController.reportAnyMessage(payload);

        assertEquals(200, response.getStatusCode().value());

        ArgumentCaptor<Report> captor = ArgumentCaptor.forClass(Report.class);
        verify(reportRepository, times(1)).save(captor.capture());

        Report savedReport = captor.getValue();
        assertNotNull(savedReport);
        assertEquals(reporter, savedReport.getReporter());
        assertEquals(reportedUser, savedReport.getReportedUser());
        assertEquals("COMMUNITY", savedReport.getChatType());
        assertEquals("Inappropriate message content", savedReport.getMessageContent());
        assertEquals("Harassment / Bullying", savedReport.getReason());
        assertEquals("PENDING", savedReport.getStatus());
        assertEquals("CSD-A", savedReport.getSectionName());
    }

    @Test
    void testReportFeedPost_Success() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Post post = Post.builder()
                .id(200L)
                .author(reportedUser)
                .college(testCollege)
                .content("Offensive feed post")
                .imageUrl("https://res.cloudinary.com/demo/image.png")
                .build();
        when(postRepository.findById(200L)).thenReturn(Optional.of(post));

        Map<String, Object> payload = new HashMap<>();
        payload.put("messageId", 200);
        payload.put("chatType", "POST");
        payload.put("reason", "Hate Speech");

        ResponseEntity<?> response = moderationController.reportAnyMessage(payload);

        assertEquals(200, response.getStatusCode().value());

        ArgumentCaptor<Report> captor = ArgumentCaptor.forClass(Report.class);
        verify(reportRepository, times(1)).save(captor.capture());

        Report savedReport = captor.getValue();
        assertNotNull(savedReport);
        assertEquals("POST", savedReport.getChatType());
        assertEquals("Offensive feed post", savedReport.getMessageContent());
        assertEquals("https://res.cloudinary.com/demo/image.png", savedReport.getMediaUrl());
        assertEquals("IMAGE", savedReport.getMediaType());
        assertEquals("Hate Speech", savedReport.getReason());
        assertEquals(reportedUser, savedReport.getReportedUser());
    }

    @Test
    void testReportDirectMessage_Success() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        DirectMessage dm = DirectMessage.builder()
                .id(300L)
                .sender(reportedUser)
                .receiver(reporter)
                .content("Inappropriate direct message")
                .messageType("TEXT")
                .build();
        when(directMessageRepository.findById(300L)).thenReturn(Optional.of(dm));

        Map<String, Object> payload = new HashMap<>();
        payload.put("messageId", 300);
        payload.put("chatType", "DIRECT");
        payload.put("reason", "Spam");

        ResponseEntity<?> response = moderationController.reportAnyMessage(payload);

        assertEquals(200, response.getStatusCode().value());

        ArgumentCaptor<Report> captor = ArgumentCaptor.forClass(Report.class);
        verify(reportRepository, times(1)).save(captor.capture());

        Report savedReport = captor.getValue();
        assertNotNull(savedReport);
        assertEquals("DIRECT", savedReport.getChatType());
        assertEquals("Inappropriate direct message", savedReport.getMessageContent());
        assertEquals(reportedUser, savedReport.getReportedUser());
    }

    @Test
    void testAdminGetAllReports_UnmasksIdentitiesCorrectly() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Report r1 = Report.builder()
                .id(1L)
                .reporter(reporter)
                .reportedUser(reportedUser)
                .chatType("COMMUNITY")
                .messageContent("Spam link http://spam.com")
                .sectionName("CSD-A")
                .reason("Spam / Misleading")
                .status("PENDING")
                .adminAction("NONE")
                .createdAt(LocalDateTime.now())
                .build();

        when(reportRepository.findAllWithUsersAndColleges()).thenReturn(Collections.singletonList(r1));

        ResponseEntity<?> response = adminController.getAllReports(null);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getBody() instanceof List);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> reportsList = (List<Map<String, Object>>) response.getBody();
        assertEquals(1, reportsList.size());

        Map<String, Object> reportMap = reportsList.get(0);
        assertEquals(1L, reportMap.get("id"));
        assertEquals("COMMUNITY", reportMap.get("chatType"));
        assertEquals("Spam link http://spam.com", reportMap.get("messageContent"));
        assertEquals("Spam / Misleading", reportMap.get("reason"));
        assertEquals("PENDING", reportMap.get("status"));

        // Verify unmasked reportedUser details
        @SuppressWarnings("unchecked")
        Map<String, Object> unmaskedUser = (Map<String, Object>) reportMap.get("reportedUser");
        assertNotNull(unmaskedUser);
        assertEquals("Bob Offender", unmaskedUser.get("realName"));
        assertEquals("GhostBob", unmaskedUser.get("ghostName"));
        assertEquals("Test University", unmaskedUser.get("collegeName"));
        assertEquals("CSD-A", unmaskedUser.get("sectionName"));

        // Verify unmasked reporter details
        @SuppressWarnings("unchecked")
        Map<String, Object> unmaskedReporter = (Map<String, Object>) reportMap.get("reporter");
        assertNotNull(unmaskedReporter);
        assertEquals("Alice Reporter", unmaskedReporter.get("realName"));
        assertEquals("GhostAlice", unmaskedReporter.get("ghostName"));
    }

    @Test
    void testAdminGetAllReports_FilteredByStatus() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));
        when(reportRepository.findByStatusWithUsersAndColleges("PENDING")).thenReturn(Collections.emptyList());

        ResponseEntity<?> response = adminController.getAllReports("PENDING");

        assertEquals(200, response.getStatusCode().value());
        verify(reportRepository, times(1)).findByStatusWithUsersAndColleges("PENDING");
        verify(reportRepository, never()).findAllWithUsersAndColleges();
    }

    @Test
    void testAdminActionReport_Dismiss() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Report r = Report.builder()
                .id(5L)
                .status("PENDING")
                .adminAction("NONE")
                .build();
        when(reportRepository.findById(5L)).thenReturn(Optional.of(r));

        ResponseEntity<?> response = adminController.actionReport(5L, Map.of("action", "DISMISS"));

        assertEquals(200, response.getStatusCode().value());
        assertEquals("DISMISSED", r.getStatus());
        assertEquals("DISMISSED", r.getAdminAction());
        verify(reportRepository, times(1)).save(r);
    }

    @Test
    void testAdminActionReport_DeleteCommunityMessage() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Message msg = Message.builder()
                .id(100L)
                .content("Nasty message")
                .messageType("TEXT")
                .build();

        Report r = Report.builder()
                .id(6L)
                .chatType("COMMUNITY")
                .reportedMessage(msg)
                .status("PENDING")
                .adminAction("NONE")
                .build();
        when(reportRepository.findById(6L)).thenReturn(Optional.of(r));

        ResponseEntity<?> response = adminController.actionReport(6L, Map.of("action", "DELETE_MESSAGE"));

        assertEquals(200, response.getStatusCode().value());
        assertEquals("RESOLVED", r.getStatus());
        assertEquals("DELETED_MESSAGE", r.getAdminAction());
        assertEquals("[This message was removed by Campus Moderation]", msg.getContent());
        verify(messageRepository, times(1)).save(msg);
        verify(reportRepository, times(1)).save(r);
    }

    @Test
    void testAdminActionReport_DeletePost() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Report r = Report.builder()
                .id(7L)
                .chatType("POST")
                .directMessageId(200L)
                .status("PENDING")
                .adminAction("NONE")
                .build();
        when(reportRepository.findById(7L)).thenReturn(Optional.of(r));

        ResponseEntity<?> response = adminController.actionReport(7L, Map.of("action", "DELETE_MESSAGE"));

        assertEquals(200, response.getStatusCode().value());
        assertEquals("RESOLVED", r.getStatus());
        assertEquals("DELETED_MESSAGE", r.getAdminAction());
        verify(postRepository, times(1)).deleteById(200L);
        verify(reportRepository, times(1)).save(r);
    }

    @Test
    void testAdminActionReport_BanUser() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Report r = Report.builder()
                .id(8L)
                .reportedUser(reportedUser)
                .status("PENDING")
                .adminAction("NONE")
                .build();
        when(reportRepository.findById(8L)).thenReturn(Optional.of(r));

        ResponseEntity<?> response = adminController.actionReport(8L, Map.of("action", "BAN_USER"));

        assertEquals(200, response.getStatusCode().value());
        assertEquals("RESOLVED", r.getStatus());
        assertEquals("BANNED_USER", r.getAdminAction());
        assertEquals(UserStatus.SUSPENDED, reportedUser.getStatus());
        verify(userRepository, times(1)).save(reportedUser);
        verify(reportRepository, times(1)).save(r);
    }

    @Test
    void testAdminActionReport_WarnUser() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Message msg = Message.builder()
                .id(101L)
                .content("Questionable remark")
                .messageType("TEXT")
                .build();

        Report r = Report.builder()
                .id(9L)
                .reportedUser(reportedUser)
                .reportedMessage(msg)
                .status("PENDING")
                .adminAction("NONE")
                .build();
        when(reportRepository.findById(9L)).thenReturn(Optional.of(r));

        ResponseEntity<?> response = adminController.actionReport(9L, Map.of(
                "action", "WARN_USER",
                "warningMessage", "Please review campus guidelines regarding respectful speech."
        ));

        assertEquals(200, response.getStatusCode().value());
        assertEquals("RESOLVED", r.getStatus());
        assertEquals("WARNED_USER", r.getAdminAction());
        assertEquals("Please review campus guidelines regarding respectful speech.", reportedUser.getWarningMessage());
        assertEquals(1, reportedUser.getWarningCount());
        assertEquals("[This message was removed by Campus Moderation]", msg.getContent());
        verify(userRepository, times(1)).save(reportedUser);
        verify(messageRepository, times(1)).save(msg);
        verify(reportRepository, times(1)).save(r);
    }

    @Test
    void testAdminActionReport_RevertSuspension() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        reportedUser.setStatus(UserStatus.SUSPENDED);
        reportedUser.setSuspensionReason("Prior offense");

        Report r = Report.builder()
                .id(10L)
                .reportedUser(reportedUser)
                .status("RESOLVED")
                .adminAction("BANNED_USER")
                .build();
        when(reportRepository.findById(10L)).thenReturn(Optional.of(r));

        ResponseEntity<?> response = adminController.actionReport(10L, Map.of("action", "REVERT_SUSPENSION"));

        assertEquals(200, response.getStatusCode().value());
        assertEquals("RESOLVED", r.getStatus());
        assertEquals("UNBANNED_USER", r.getAdminAction());
        assertEquals(UserStatus.ACTIVE, reportedUser.getStatus());
        assertNull(reportedUser.getSuspensionReason());
        verify(userRepository, times(1)).save(reportedUser);
        verify(reportRepository, times(1)).save(r);
    }

    @Test
    void testFeedAlgorithm_InstagramScoring() {
        Post p1 = Post.builder()
                .id(1L)
                .college(testCollege)
                .content("Viral post with high comments and image")
                .imageUrl("https://example.com/photo.jpg")
                .sharesCount(5)
                .createdAt(LocalDateTime.now().minusMinutes(30))
                .build();

        Post p2 = Post.builder()
                .id(2L)
                .college(testCollege)
                .content("Old post from 3 days ago")
                .sharesCount(0)
                .createdAt(LocalDateTime.now().minusDays(3))
                .build();

        double s1 = com.ghostcommunity.backend.controller.FeedController.calculateInstagramScore(p1, testCollege.getId(), 20, 15);
        double s2 = com.ghostcommunity.backend.controller.FeedController.calculateInstagramScore(p2, testCollege.getId(), 5, 0);

        assertTrue(s1 > s2, "Fresh viral post with media should score significantly higher than old low-engagement post");
    }

    @Test
    void testPurgeAllUserData_InvalidKey() {
        org.springframework.test.util.ReflectionTestUtils.setField(adminController, "adminMasterKey", "secureTestKey!");
        reporter.setAdmin(true);
        ResponseEntity<?> res = adminController.purgeAllUserData(Map.of("key", "wrongKey"));
        assertEquals(403, res.getStatusCode().value());
        verify(jdbcTemplate, never()).execute(anyString());
    }

    @Test
    void testPurgeAllUserData_Success() {
        org.springframework.test.util.ReflectionTestUtils.setField(adminController, "adminMasterKey", "secureTestKey!");
        reporter.setAdmin(true);
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));
        ResponseEntity<?> res = adminController.purgeAllUserData(Map.of("key", "secureTestKey!"));
        assertEquals(200, res.getStatusCode().value());
        verify(jdbcTemplate, atLeastOnce()).execute(contains("TRUNCATE TABLE"));
    }

    @Test
    void testAppMetaEndpoints_VersionPrivacyAndAccountDeletion() {
        var controller = new com.ghostcommunity.backend.controller.AppMetaController();
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "latestVersionCode", 2);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "minVersionCode", 1);
        org.springframework.test.util.ReflectionTestUtils.setField(
                controller, "storeUrl", "https://play.google.com/store/apps/details?id=com.ghosthub.app");

        ResponseEntity<Map<String, Object>> verResp = controller.getAppVersion();
        assertEquals(200, verResp.getStatusCode().value());
        assertEquals(2, verResp.getBody().get("latestVersionCode"));
        assertEquals(1, verResp.getBody().get("minVersionCode"));
        assertEquals("https://play.google.com/store/apps/details?id=com.ghosthub.app",
                verResp.getBody().get("storeUrl"));

        ResponseEntity<String> privResp = controller.privacyPolicy();
        assertEquals(200, privResp.getStatusCode().value());
        assertTrue(privResp.getBody().contains("supportghosthub@gmail.com"));

        ResponseEntity<String> delResp = controller.accountDeletion();
        assertEquals(200, delResp.getStatusCode().value());
        assertTrue(delResp.getBody().contains("Delete Your GHOST Account"));
    }

    @Test
    void testReportPostVideoAndCaptionedImageAndPostShare_ExtractCleanMediaUrl() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));
        // 1. Feed VIDEO post report
        Post videoPost = Post.builder()
                .id(301L)
                .author(reportedUser)
                .college(testCollege)
                .content("Campus fest teaser")
                .videoUrl("https://res.cloudinary.com/demo/video/upload/v1/fest.mp4")
                .build();
        when(postRepository.findById(301L)).thenReturn(Optional.of(videoPost));
        when(reportRepository.save(any(Report.class))).thenAnswer(inv -> inv.getArgument(0));

        ResponseEntity<?> resVideo = moderationController.reportAnyMessage(Map.of(
                "messageId", 301L,
                "chatType", "POST",
                "reason", "Inappropriate"
        ));
        assertEquals(200, resVideo.getStatusCode().value());

        ArgumentCaptor<Report> cap = ArgumentCaptor.forClass(Report.class);
        verify(reportRepository, times(1)).save(cap.capture());
        assertEquals("https://res.cloudinary.com/demo/video/upload/v1/fest.mp4", cap.getValue().getMediaUrl());
        assertEquals("VIDEO", cap.getValue().getMediaType());

        // 2. Community image with caption separates URL from caption cleanly
        Message imgMsg = Message.builder()
                .id(302L)
                .author(reportedUser)
                .destinationSection(testSection)
                .messageType("IMAGE")
                .content("https://res.cloudinary.com/demo/image/upload/v1/pic.jpg\nLook at this caption")
                .build();
        when(messageRepository.findById(302L)).thenReturn(Optional.of(imgMsg));

        moderationController.reportAnyMessage(Map.of(
                "messageId", 302L,
                "chatType", "COMMUNITY",
                "reason", "Spam"
        ));
        verify(reportRepository, times(2)).save(cap.capture());
        assertEquals("https://res.cloudinary.com/demo/image/upload/v1/pic.jpg", cap.getValue().getMediaUrl());
        assertEquals("IMAGE", cap.getValue().getMediaType());
        assertTrue(cap.getValue().getMessageContent().contains("Look at this caption"));

        // 3. [POST_SHARE] video extracts videoUrl cleanly
        Message shareMsg = Message.builder()
                .id(303L)
                .author(reportedUser)
                .destinationSection(testSection)
                .messageType("POST_SHARE")
                .content("[POST_SHARE]{\"postId\":32,\"videoUrl\":\"https://res.cloudinary.com/demo/video/upload/v1/clip.mp4\",\"caption\":\"launching soon\"}")
                .build();
        when(messageRepository.findById(303L)).thenReturn(Optional.of(shareMsg));

        moderationController.reportAnyMessage(Map.of(
                "messageId", 303L,
                "chatType", "COMMUNITY",
                "reason", "Explicit"
        ));
        verify(reportRepository, times(3)).save(cap.capture());
        assertEquals("https://res.cloudinary.com/demo/video/upload/v1/clip.mp4", cap.getValue().getMediaUrl());
        assertEquals("VIDEO", cap.getValue().getMediaType());
    }

    @Test
    void testActionReport_DeleteContentOnPost_CleansUpDependenciesBeforeDeletingPost() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Post likedPost = Post.builder()
                .id(62L)
                .author(reportedUser)
                .college(testCollege)
                .content("Reported flower photo")
                .imageUrl("https://res.cloudinary.com/demo/image/upload/v1/flower.jpg")
                .build();
        Report postReport = Report.builder()
                .id(500L)
                .reporter(reporter)
                .reportedUser(reportedUser)
                .directMessageId(62L)
                .chatType("POST")
                .reason("Spam / Misleading")
                .status("PENDING")
                .build();

        when(reportRepository.findById(500L)).thenReturn(Optional.of(postReport));

        ResponseEntity<?> response = adminController.actionReport(500L, Map.of("action", "DELETE_MESSAGE"));
        assertEquals(200, response.getStatusCode().value());

        var order = inOrder(jdbcTemplate, postRepository);
        order.verify(jdbcTemplate).update("DELETE FROM comment_likes WHERE comment_id IN (SELECT id FROM comments WHERE post_id = ?)", 62L);
        order.verify(jdbcTemplate).update("UPDATE comments SET parent_comment_id = NULL WHERE post_id = ?", 62L);
        order.verify(jdbcTemplate).update("DELETE FROM comments WHERE post_id = ?", 62L);
        order.verify(jdbcTemplate).update("DELETE FROM post_likes WHERE post_id = ?", 62L);
        order.verify(jdbcTemplate).update("DELETE FROM saved_posts WHERE post_id = ?", 62L);
        order.verify(postRepository).deleteById(62L);

        assertEquals("RESOLVED", postReport.getStatus());
        assertEquals("DELETED_MESSAGE", postReport.getAdminAction());
    }

    @Test
    void testActionReport_WarnUserOnPost_SendsWarningAndSafelyDeletesPost() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Report postReport = Report.builder()
                .id(501L)
                .reporter(reporter)
                .reportedUser(reportedUser)
                .directMessageId(63L)
                .chatType("POST")
                .reason("Harassment")
                .status("PENDING")
                .build();

        when(reportRepository.findById(501L)).thenReturn(Optional.of(postReport));

        ResponseEntity<?> response = adminController.actionReport(
                501L,
                Map.of("action", "WARN_USER", "warningMessage", "Please follow campus rules")
        );
        assertEquals(200, response.getStatusCode().value());

        assertEquals(1, reportedUser.getWarningCount());
        assertEquals("Please follow campus rules", reportedUser.getWarningMessage());
        verify(jdbcTemplate).update("DELETE FROM post_likes WHERE post_id = ?", 63L);
        verify(postRepository).deleteById(63L);
        assertEquals("RESOLVED", postReport.getStatus());
        assertEquals("WARNED_USER", postReport.getAdminAction());
    }

    @Test
    void testAdminDeleteMessage_CleansUpReactionsAndReportsBeforeDeletingMessage() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));

        Message sharedMsg = Message.builder()
                .id(800L)
                .author(reportedUser)
                .college(testCollege)
                .destinationSection(testSection)
                .messageType("POST_SHARE")
                .content("[POST_SHARE]{\"postId\":62}")
                .build();
        when(messageRepository.findById(800L)).thenReturn(Optional.of(sharedMsg));

        ResponseEntity<?> response = adminController.deleteMessage(800L);
        assertEquals(200, response.getStatusCode().value());

        var order = inOrder(messageReactionRepository, reportRepository, messageRepository);
        order.verify(messageReactionRepository).deleteByMessageId(800L);
        order.verify(reportRepository).detachReportsForMessage(800L);
        order.verify(messageRepository).delete(sharedMsg);
    }

    @Test
    void testAdminDeleteCollege_CleansUpPostDependenciesBeforeDeletingCollege() {
        when(userRepository.findById(1L)).thenReturn(Optional.of(reporter));
        when(collegeRepository.findById(1L)).thenReturn(Optional.of(testCollege));
        when(sectionRepository.findByCollegeId(1L)).thenReturn(List.of());
        when(userRepository.findByCollegeId(1L)).thenReturn(List.of());

        Post collegePost = Post.builder()
                .id(900L)
                .author(reportedUser)
                .college(testCollege)
                .content("Liked post inside college")
                .build();
        when(postRepository.findByCollegeIdOrderByCreatedAtDesc(eq(1L), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(collegePost)));

        ResponseEntity<?> response = adminController.deleteCollege(1L);
        assertEquals(200, response.getStatusCode().value());

        var order = inOrder(jdbcTemplate, postRepository, collegeRepository);
        order.verify(jdbcTemplate).update("DELETE FROM post_likes WHERE post_id = ?", 900L);
        order.verify(postRepository).deleteById(900L);
        order.verify(collegeRepository).delete(testCollege);
    }
}
