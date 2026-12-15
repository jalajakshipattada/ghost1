package com.ghostcommunity.backend;

import com.ghostcommunity.backend.controller.CommunityController;
import com.ghostcommunity.backend.model.College;
import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SectionProfilePhotoTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private SectionRepository sectionRepository;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private Authentication authentication;

    @Mock
    private SecurityContext securityContext;

    @InjectMocks
    private CommunityController communityController;

    private College college;
    private College otherCollege;
    private Section csdA;
    private Section cseC;
    private User memberOfCsdA;
    private User memberOfCseC;
    private User adminUser;
    private User outsiderUser;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        ReflectionTestUtils.setField(communityController, "messagingTemplate", messagingTemplate);

        college = College.builder().id(1L).name("Canara Engineering College").build();
        otherCollege = College.builder().id(2L).name("Other College").build();

        csdA = Section.builder().id(10L).name("CSD-2022-A").college(college).build();
        cseC = Section.builder().id(11L).name("CSE-C").college(college).build();

        memberOfCsdA = User.builder()
                .id(101L)
                .email("a@canara.edu")
                .passwordHash("h")
                .realName("Alice")
                .ghostName("PhantomFox")
                .college(college)
                .primarySection(csdA)
                .status(UserStatus.ACTIVE)
                .build();

        memberOfCseC = User.builder()
                .id(102L)
                .email("b@canara.edu")
                .passwordHash("h")
                .realName("Bob")
                .ghostName("ShadowOwl")
                .college(college)
                .primarySection(cseC)
                .status(UserStatus.ACTIVE)
                .build();

        adminUser = User.builder()
                .id(103L)
                .email("admin@canara.edu")
                .passwordHash("h")
                .realName("Admin")
                .ghostName("AdminGhost")
                .college(college)
                .primarySection(csdA)
                .status(UserStatus.ACTIVE)
                .isAdmin(true)
                .build();

        outsiderUser = User.builder()
                .id(104L)
                .email("out@other.edu")
                .passwordHash("h")
                .realName("Eve")
                .ghostName("NightHawk")
                .college(otherCollege)
                .status(UserStatus.ACTIVE)
                .build();

        SecurityContextHolder.setContext(securityContext);
        when(securityContext.getAuthentication()).thenReturn(authentication);
        when(sectionRepository.findById(10L)).thenReturn(Optional.of(csdA));
        when(sectionRepository.findById(11L)).thenReturn(Optional.of(cseC));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(User user) {
        UserDetailsImpl details = new UserDetailsImpl(
                user.getId(),
                user.getEmail(),
                "pwd",
                user.getStatus(),
                user.getCollege() != null ? user.getCollege().getId() : null,
                List.of()
        );
        when(authentication.getPrincipal()).thenReturn(details);
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
    }

    @Test
    void sectionMemberCanSetAndRemoveSectionProfilePhotoAndBroadcast() {
        authenticateAs(memberOfCsdA);

        ResponseEntity<?> resp = communityController.updateSectionProfilePhoto(
                10L,
                Map.of("profileImageUrl", "https://res.cloudinary.com/demo/image/upload/group.jpg")
        );
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals("https://res.cloudinary.com/demo/image/upload/group.jpg", csdA.getProfileImageUrl());
        verify(sectionRepository, times(1)).save(csdA);
        verify(messagingTemplate).convertAndSend(eq("/topic/section/10"), any(Object.class));

        ResponseEntity<?> removeResp = communityController.updateSectionProfilePhoto(
                10L,
                Map.of("profileImageUrl", "")
        );
        assertEquals(HttpStatus.OK, removeResp.getStatusCode());
        assertNull(csdA.getProfileImageUrl());
    }

    @Test
    void otherSectionMemberCannotModifyAnotherSectionsProfilePhoto() {
        authenticateAs(memberOfCseC);

        ResponseEntity<?> getResp = communityController.getSectionProfile(10L);
        assertEquals(HttpStatus.OK, getResp.getStatusCode());
        assertEquals(false, ((Map<?, ?>) getResp.getBody()).get("canEdit"));

        ResponseEntity<?> putResp = communityController.updateSectionProfilePhoto(
                10L,
                Map.of("profileImageUrl", "https://res.cloudinary.com/demo/image/upload/hijack.jpg")
        );
        assertEquals(HttpStatus.FORBIDDEN, putResp.getStatusCode());
        assertNull(csdA.getProfileImageUrl());
        verify(sectionRepository, never()).save(any());
    }

    @Test
    void adminCanUpdateAnyCollegeSectionButOutsideCollegeIsBlocked() {
        authenticateAs(adminUser);
        ResponseEntity<?> adminResp = communityController.updateSectionProfilePhoto(
                11L,
                Map.of("profileImageUrl", "https://res.cloudinary.com/demo/image/upload/csec.jpg")
        );
        assertEquals(HttpStatus.OK, adminResp.getStatusCode());
        assertEquals("https://res.cloudinary.com/demo/image/upload/csec.jpg", cseC.getProfileImageUrl());

        authenticateAs(outsiderUser);
        ResponseEntity<?> outsiderResp = communityController.updateSectionProfilePhoto(
                10L,
                Map.of("profileImageUrl", "https://res.cloudinary.com/demo/image/upload/bad.jpg")
        );
        assertEquals(HttpStatus.FORBIDDEN, outsiderResp.getStatusCode());
    }
}
