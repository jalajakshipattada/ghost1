package com.ghostcommunity.backend.pub.controller;

import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.pub.model.PubNotifyWaitlist;
import com.ghostcommunity.backend.pub.payload.PubPayloads.*;
import com.ghostcommunity.backend.pub.repository.PubNotifyWaitlistRepository;
import com.ghostcommunity.backend.pub.service.PubRoomEngine;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * REST endpoints for Ghost Pub room status, atomic 20-seat entry/exit,
 * waitlist "Notify Me" subscriptions, and aesthetic avatar customization.
 * All college boundaries and ghostName-only identities are enforced server-side.
 */
@CrossOrigin(origins = "*", maxAge = 3600)
@RestController
@RequestMapping("/api/pub")
@RequiredArgsConstructor
public class PubRestController {

    private final PubRoomEngine roomEngine;
    private final PubNotifyWaitlistRepository waitlistRepository;
    private final UserRepository userRepository;

    @GetMapping("/status")
    public ResponseEntity<?> getPubStatus() {
        User user = requireCurrentUser();
        Long collegeId = requireVerifiedCollegeId(user);
        boolean waitlisted = waitlistRepository.existsByCollegeIdAndUserId(collegeId, user.getId());
        return ResponseEntity.ok(roomEngine.getStatus(collegeId, waitlisted));
    }

    @PostMapping("/join")
    public ResponseEntity<?> joinPub() {
        User user = requireCurrentUser();
        requireVerifiedCollegeId(user);
        PubJoinResultDto result = roomEngine.tryJoin(user);
        if (!result.isAllowed()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(result);
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/leave")
    public ResponseEntity<?> leavePub() {
        User user = requireCurrentUser();
        Long collegeId = requireVerifiedCollegeId(user);
        PubStatusDto updated = roomEngine.leaveRoom(collegeId, user.getId());
        return ResponseEntity.ok(updated);
    }

    @PostMapping("/notify-me")
    public ResponseEntity<?> subscribeNextOpen() {
        User user = requireCurrentUser();
        Long collegeId = requireVerifiedCollegeId(user);
        if (!waitlistRepository.existsByCollegeIdAndUserId(collegeId, user.getId())) {
            waitlistRepository.save(PubNotifyWaitlist.builder()
                    .collegeId(collegeId)
                    .userId(user.getId())
                    .build());
        }
        return ResponseEntity.ok(Map.of(
                "subscribed", true,
                "collegeId", collegeId,
                "message", "You'll be notified as soon as Ghost Pub opens!"
        ));
    }

    @GetMapping("/avatar")
    public ResponseEntity<?> getMyAvatar() {
        User user = requireCurrentUser();
        return ResponseEntity.ok(Map.of(
                "ghostName", PubRoomEngine.resolveGhostNameOnly(user),
                "avatar", roomEngine.getOrCreateAvatarDto(user.getId())
        ));
    }

    @PutMapping("/avatar")
    public ResponseEntity<?> updateMyAvatar(@RequestBody PubAvatarDto request) {
        User user = requireCurrentUser();
        PubAvatarDto saved = roomEngine.saveAvatar(user.getId(), request);
        return ResponseEntity.ok(Map.of(
                "ghostName", PubRoomEngine.resolveGhostNameOnly(user),
                "avatar", saved
        ));
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<?> handleValidation(RuntimeException ex) {
        return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
    }

    private User requireCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserDetailsImpl userDetails)) {
            throw new IllegalStateException("Authentication required");
        }
        return userRepository.findByIdWithSectionAndCollege(userDetails.getId())
                .orElseGet(() -> userRepository.findById(userDetails.getId())
                        .orElseThrow(() -> new IllegalStateException("User not found")));
    }

    private Long requireVerifiedCollegeId(User user) {
        if (user.getCollege() == null || user.getCollege().getId() == null) {
            throw new IllegalArgumentException("Verified college required for Ghost Pub");
        }
        return user.getCollege().getId();
    }
}
