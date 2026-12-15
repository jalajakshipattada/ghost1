package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
public class CommunityController {

    private final UserRepository userRepository;
    private final SectionRepository sectionRepository;

    @Autowired(required = false)
    private SimpMessagingTemplate messagingTemplate;

    // Secure DTO: Intentionally omits the Ghost Name!
    record MemberDto(Long id, String realName, String primarySectionName, String profileImageUrl) {}

    @GetMapping("/section/{sectionId}/members")
    public ResponseEntity<?> getSectionMembers(@PathVariable Long sectionId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User currentUser = userRepository.findById(userDetails.getId()).orElseThrow();

        Section section = sectionRepository.findById(sectionId)
                .orElseThrow(() -> new RuntimeException("Section not found"));
                
        // Security Rule: A user can only view members of communities within their own college
        if (!section.getCollege().getId().equals(currentUser.getCollege().getId())) {
            return ResponseEntity.status(403).body("Error: You are not authorized to view members of another college.");
        }

        // Fetch users and map to safe DTO
        List<MemberDto> members = userRepository.findByPrimarySectionIdAndStatus(sectionId, UserStatus.ACTIVE)
                .stream()
                .map(user -> new MemberDto(user.getId(), user.getRealName(), user.getPrimarySection().getName(), user.getProfileImageUrl()))
                .toList();

        return ResponseEntity.ok(members);
    }

    @GetMapping("/all-college/members")
    public ResponseEntity<?> getAllCollegeMembers() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User currentUser = userRepository.findById(userDetails.getId()).orElseThrow();

        // Automatically scoped to the user's own college
        List<MemberDto> members = userRepository.findByCollegeIdAndStatus(currentUser.getCollege().getId(), UserStatus.ACTIVE)
                .stream()
                .map(user -> new MemberDto(user.getId(), user.getRealName(), user.getPrimarySection().getName(), user.getProfileImageUrl()))
                .toList();

        return ResponseEntity.ok(members);
    }

    private boolean canEditSectionProfile(User user, Section section) {
        if (user == null || section == null) {
            return false;
        }
        if (user.isAdmin()) {
            return true;
        }
        return user.getPrimarySection() != null
                && user.getPrimarySection().getId() != null
                && user.getPrimarySection().getId().equals(section.getId());
    }

    @GetMapping("/section/{sectionId}/profile")
    public ResponseEntity<?> getSectionProfile(@PathVariable Long sectionId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User currentUser = userRepository.findById(userDetails.getId()).orElseThrow();

        Section section = sectionRepository.findById(sectionId)
                .orElseThrow(() -> new RuntimeException("Section not found"));

        if (currentUser.getCollege() == null
                || section.getCollege() == null
                || !section.getCollege().getId().equals(currentUser.getCollege().getId())) {
            return ResponseEntity.status(403).body(Map.of(
                    "error", "You are not authorized to view sections outside your college."
            ));
        }

        Map<String, Object> body = new HashMap<>();
        body.put("sectionId", section.getId());
        body.put("name", section.getName());
        body.put("profileImageUrl", section.getProfileImageUrl() != null ? section.getProfileImageUrl() : "");
        body.put("canEdit", canEditSectionProfile(currentUser, section));
        return ResponseEntity.ok(body);
    }

    @PutMapping("/section/{sectionId}/profile-photo")
    public ResponseEntity<?> updateSectionProfilePhoto(
            @PathVariable Long sectionId,
            @RequestBody(required = false) Map<String, String> body) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        UserDetailsImpl userDetails = (UserDetailsImpl) authentication.getPrincipal();
        User currentUser = userRepository.findById(userDetails.getId()).orElseThrow();

        Section section = sectionRepository.findById(sectionId)
                .orElseThrow(() -> new RuntimeException("Section not found"));

        if (currentUser.getCollege() == null
                || section.getCollege() == null
                || !section.getCollege().getId().equals(currentUser.getCollege().getId())) {
            return ResponseEntity.status(403).body(Map.of(
                    "error", "You cannot modify sections outside your college."
            ));
        }

        if (!canEditSectionProfile(currentUser, section)) {
            return ResponseEntity.status(403).body(Map.of(
                    "error", "Only members of " + section.getName() + " can change this section's profile photo."
            ));
        }

        String rawUrl = body != null ? body.get("profileImageUrl") : null;
        String cleanUrl = (rawUrl != null && !rawUrl.trim().isEmpty()) ? rawUrl.trim() : null;
        if (cleanUrl != null) {
            String lower = cleanUrl.toLowerCase();
            if ((!lower.startsWith("https://") && !lower.startsWith("http://")) || cleanUrl.length() > 1000) {
                return ResponseEntity.badRequest().body(Map.of(
                        "error", "Invalid image URL."
                ));
            }
        }

        section.setProfileImageUrl(cleanUrl);
        sectionRepository.save(section);

        String safeUrl = cleanUrl != null ? cleanUrl : "";
        if (messagingTemplate != null) {
            Map<String, Object> wsPayload = new HashMap<>();
            wsPayload.put("action", "SECTION_PHOTO_UPDATE");
            wsPayload.put("sectionId", sectionId);
            wsPayload.put("profileImageUrl", safeUrl);
            messagingTemplate.convertAndSend("/topic/section/" + sectionId, (Object) wsPayload);
        }

        Map<String, Object> resp = new HashMap<>();
        resp.put("sectionId", section.getId());
        resp.put("profileImageUrl", safeUrl);
        resp.put("canEdit", true);
        return ResponseEntity.ok(resp);
    }
}

