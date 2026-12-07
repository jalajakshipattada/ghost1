package com.ghostcommunity.backend.controller;

import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.payload.RallyPayload.*;
import com.ghostcommunity.backend.repository.UserRepository;
import com.ghostcommunity.backend.security.UserDetailsImpl;
import com.ghostcommunity.backend.service.RallyMatchmakingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequiredArgsConstructor
@CrossOrigin(origins = "*", maxAge = 3600)
public class RallyGameController {

    private final RallyMatchmakingService matchmakingService;
    private final UserRepository userRepository;

    // --- STOMP WebSocket Mappings ---

    @MessageMapping("/rally/join")
    public void onPlayerJoin(@Payload JoinRequest request) {
        log.info("[Rally WS] Join request from {} ({})", request.getPlayerName(), request.getBranch());
        matchmakingService.joinOrCreateRoom(request);
    }

    @MessageMapping("/rally/telemetry")
    public void onPlayerTelemetry(@Payload Telemetry telemetry) {
        matchmakingService.handleTelemetry(telemetry);
    }

    @MessageMapping("/rally/finish")
    public void onPlayerFinish(@Payload FinishEvent finishEvent) {
        log.info("[Rally WS] Finish event for {} (Rank: {})", finishEvent.getPlayerName(), finishEvent.getRank());
        matchmakingService.recordFinish(finishEvent);
    }

    // --- REST API Endpoints ---

    @GetMapping("/api/rally/leaderboard")
    public ResponseEntity<LeaderboardResponse> getMyLeaderboard() {
        Long collegeId = 1L;
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof UserDetailsImpl userDetails) {
                User user = userRepository.findById(userDetails.getId()).orElse(null);
                if (user != null && user.getCollege() != null) {
                    collegeId = user.getCollege().getId();
                }
            }
        } catch (Exception ignored) {}
        LeaderboardResponse lb = matchmakingService.getLeaderboard(collegeId);
        return ResponseEntity.ok(lb);
    }

    @GetMapping("/api/rally/leaderboard/{collegeId}")
    public ResponseEntity<LeaderboardResponse> getLeaderboard(@PathVariable Long collegeId) {
        LeaderboardResponse lb = matchmakingService.getLeaderboard(collegeId);
        return ResponseEntity.ok(lb);
    }

    @PostMapping("/api/rally/join")
    public ResponseEntity<RoomState> restJoinRoom(@RequestBody JoinRequest request) {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof UserDetailsImpl userDetails) {
                User user = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElse(null);
                if (user != null) {
                    if (user.getCollege() != null) {
                        request.setCollegeId(user.getCollege().getId());
                    }
                    if (user.getPrimarySection() != null) {
                        request.setBranch(user.getPrimarySection().getName());
                    }
                    if (user.getRealName() != null && !user.getRealName().isBlank() && !user.getRealName().equalsIgnoreCase("Student")) {
                        request.setPlayerName(user.getRealName().trim());
                    }
                }
            }
        } catch (Exception ignored) {}
        RoomState room = matchmakingService.joinOrCreateRoom(request);
        return ResponseEntity.ok(room);
    }

    @GetMapping("/api/rally/room/{collegeId}/{roomId}")
    public ResponseEntity<?> getRoomStatus(@PathVariable Long collegeId, @PathVariable String roomId) {
        RoomState room = matchmakingService.getRoomState(collegeId, roomId);
        if (room == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(room);
    }

    @PostMapping("/api/rally/leave")
    public ResponseEntity<?> leaveRoom(@RequestBody java.util.Map<String, Object> body) {
        Long collegeId = 1L;
        if (body.get("collegeId") instanceof Number n) {
            collegeId = n.longValue();
        }
        String roomId = body.get("roomId") != null ? body.get("roomId").toString() : null;
        String playerId = body.get("playerId") != null ? body.get("playerId").toString() : null;
        matchmakingService.leaveRoom(collegeId, roomId, playerId);
        return ResponseEntity.ok(java.util.Map.of("success", true));
    }

    @PostMapping("/api/rally/solo-started")
    public ResponseEntity<?> notifySoloStarted(@RequestBody(required = false) java.util.Map<String, Object> body) {
        Long collegeId = null;
        Long actorUserId = null;
        String playerName = body != null && body.get("playerName") != null ? body.get("playerName").toString() : null;
        String branch = body != null && body.get("branch") != null ? body.get("branch").toString() : null;
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof UserDetailsImpl userDetails) {
                User user = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElse(null);
                if (user != null) {
                    actorUserId = user.getId();
                    if (user.getCollege() != null) {
                        collegeId = user.getCollege().getId();
                    }
                    if (user.getPrimarySection() != null) {
                        branch = user.getPrimarySection().getName();
                    }
                    if (user.getRealName() != null && !user.getRealName().isBlank() && !user.getRealName().equalsIgnoreCase("Student")) {
                        playerName = user.getRealName().trim();
                    } else if (user.getGhostName() != null && !user.getGhostName().isBlank()) {
                        playerName = user.getGhostName().trim();
                    }
                }
            }
        } catch (Exception ignored) {}
        boolean notified = matchmakingService.notifySoloStarted(collegeId, actorUserId, playerName, branch);
        return ResponseEntity.ok(java.util.Map.of("notified", notified));
    }

    @PostMapping("/api/rally/finish")
    public ResponseEntity<FinishEvent> restFinishRace(@RequestBody FinishEvent finishEvent) {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof UserDetailsImpl userDetails) {
                User user = userRepository.findByIdWithSectionAndCollege(userDetails.getId()).orElse(null);
                if (user != null) {
                    if (user.getCollege() != null) {
                        finishEvent.setCollegeId(user.getCollege().getId());
                    }
                    if (user.getPrimarySection() != null) {
                        finishEvent.setBranch(user.getPrimarySection().getName());
                    }
                    if (user.getRealName() != null && !user.getRealName().isBlank() && !user.getRealName().equalsIgnoreCase("Student")) {
                        finishEvent.setPlayerName(user.getRealName().trim());
                    }
                }
            }
        } catch (Exception ignored) {}
        FinishEvent result = matchmakingService.recordFinish(finishEvent);
        return ResponseEntity.ok(result);
    }
}
