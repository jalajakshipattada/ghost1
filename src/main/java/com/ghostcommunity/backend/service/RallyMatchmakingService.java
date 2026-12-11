package com.ghostcommunity.backend.service;

import com.ghostcommunity.backend.model.Section;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.payload.RallyPayload.*;
import com.ghostcommunity.backend.repository.SectionRepository;
import com.ghostcommunity.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class RallyMatchmakingService {

    private final SimpMessagingTemplate messagingTemplate;
    private final SectionRepository sectionRepository;
    private final UserRepository userRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationService notificationService;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final AtomicInteger roomCounter = new AtomicInteger(100);

    // CollegeId -> (RoomId -> RoomStateInternal)
    private final ConcurrentHashMap<Long, ConcurrentHashMap<String, RoomStateInternal>> collegeRooms = new ConcurrentHashMap<>();

    // CollegeId -> (BranchName -> Points)
    private final ConcurrentHashMap<Long, ConcurrentHashMap<String, AtomicInteger>> collegeBranchPoints = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ConcurrentHashMap<String, AtomicInteger>> collegeBranchWins = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, List<FinishEvent>> recentFinishes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Long> lastSoloNotifyAtMs = new ConcurrentHashMap<>();

    private static final int MIN_PLAYERS_TO_START = 2;
    private static final int MAX_PLAYERS_PER_ROOM = 10;
    private static final int COUNTDOWN_SECONDS = 20;
    private static final long SOLO_NOTIFY_COOLDOWN_MS = 30 * 1000L;
    private static final int[] TOP_3_POINTS = {5, 3, 1};

    public static int calculatePointsForRank(int rank) {
        if (rank >= 1 && rank <= TOP_3_POINTS.length) {
            return TOP_3_POINTS[rank - 1];
        }
        return 0;
    }

    private static class RoomStateInternal {
        String roomId;
        Long collegeId;
        String status = "WAITING"; // WAITING, COUNTDOWN, RACING, FINISHED
        int countdown = COUNTDOWN_SECONDS;
        ConcurrentHashMap<String, PlayerInfo> players = new ConcurrentHashMap<>();
        List<FinishEvent> finishes = new CopyOnWriteArrayList<>();
        ScheduledFuture<?> countdownTask = null;
    }

    @PostConstruct
    public void init() {
        log.info("[RallyMatchmakingService] Initialized real-time multiplayer rally service.");
    }

    public synchronized RoomState joinOrCreateRoom(JoinRequest req) {
        Long collegeId = req.getCollegeId() != null ? req.getCollegeId() : 1L;
        collegeRooms.putIfAbsent(collegeId, new ConcurrentHashMap<>());
        var rooms = collegeRooms.get(collegeId);

        // 1. Search for an available open room (WAITING or COUNTDOWN with < 10 players)
        RoomStateInternal targetRoom = null;
        for (RoomStateInternal r : rooms.values()) {
            if ((r.status.equals("WAITING") || r.status.equals("COUNTDOWN")) && r.players.size() < MAX_PLAYERS_PER_ROOM) {
                targetRoom = r;
                break;
            }
        }

        // 2. If all existing rooms are RACING or full, dynamically create a new room!
        if (targetRoom == null) {
            String newRoomId = "col_" + collegeId + "_r" + roomCounter.incrementAndGet();
            targetRoom = new RoomStateInternal();
            targetRoom.roomId = newRoomId;
            targetRoom.collegeId = collegeId;
            rooms.put(newRoomId, targetRoom);
            log.info("[Rally] Created dynamic new room {} for college {}", newRoomId, collegeId);
        }

        // 3. Add player to the room (idempotent if already in this room)
        String pId = req.getPlayerId() != null ? req.getPlayerId() : "guest_" + System.nanoTime();
        if (!targetRoom.players.containsKey(pId)) {
            int nextGridSlot = targetRoom.players.size() + 1;
            PlayerInfo pInfo = PlayerInfo.builder()
                    .playerId(pId)
                    .playerName(req.getPlayerName() != null ? req.getPlayerName() : "Racer")
                    .branch(req.getBranch() != null ? req.getBranch() : "CSE-1")
                    .gridSlot(nextGridSlot)
                    .ready(true)
                    .build();
            targetRoom.players.put(pId, pInfo);
            log.info("[Rally] Player {} ({}) joined room {}. Total players: {}",
                    pInfo.getPlayerName(), pInfo.getBranch(), targetRoom.roomId, targetRoom.players.size());
        }

        // 4. Check minimum 2 players rule
        if (targetRoom.players.size() >= MIN_PLAYERS_TO_START && targetRoom.status.equals("WAITING")) {
            startCountdown(targetRoom);
        }

        RoomState state = buildRoomState(targetRoom);
        broadcastRoomState(targetRoom);
        return state;
    }

    public synchronized RoomState getRoomState(Long collegeId, String roomId) {
        if (collegeId == null) collegeId = 1L;
        var rooms = collegeRooms.get(collegeId);
        if (rooms == null || roomId == null) return null;
        RoomStateInternal room = rooms.get(roomId);
        return room != null ? buildRoomState(room) : null;
    }

    public synchronized void leaveRoom(Long collegeId, String roomId, String playerId) {
        if (collegeId == null) collegeId = 1L;
        var rooms = collegeRooms.get(collegeId);
        if (rooms == null || roomId == null || playerId == null) return;
        RoomStateInternal room = rooms.get(roomId);
        if (room == null) return;

        if (room.players.remove(playerId) != null) {
            log.info("[Rally] Player {} left room {}. Remaining: {}", playerId, roomId, room.players.size());
            if (room.players.isEmpty() && !room.status.equals("RACING")) {
                if (room.countdownTask != null) room.countdownTask.cancel(false);
                rooms.remove(roomId);
                return;
            }
            if (room.status.equals("COUNTDOWN") && room.players.size() < MIN_PLAYERS_TO_START) {
                if (room.countdownTask != null) room.countdownTask.cancel(false);
                room.status = "WAITING";
                room.countdown = COUNTDOWN_SECONDS;
            }
            broadcastRoomState(room);
        }
    }

    private void startCountdown(RoomStateInternal room) {
        room.status = "COUNTDOWN";
        room.countdown = COUNTDOWN_SECONDS;

        if (room.countdownTask != null && !room.countdownTask.isDone()) {
            room.countdownTask.cancel(true);
        }

        room.countdownTask = scheduler.scheduleAtFixedRate(() -> {
            try {
                synchronized (RallyMatchmakingService.this) {
                    if (!room.status.equals("COUNTDOWN")) {
                        if (room.countdownTask != null) room.countdownTask.cancel(false);
                        return;
                    }
                    if (room.countdown > 1) {
                        room.countdown--;
                        broadcastRoomState(room);
                    } else {
                        // Launch Race!
                        room.countdown = 0;
                        room.status = "RACING";
                        broadcastRoomState(room);
                        if (room.countdownTask != null) room.countdownTask.cancel(false);
                        log.info("[Rally] Race launched in room {} with {} players!", room.roomId, room.players.size());
                    }
                }
            } catch (Exception e) {
                log.error("[Rally] Error during countdown tick", e);
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    public void handleTelemetry(Telemetry telemetry) {
        if (telemetry == null || telemetry.getRoomId() == null) return;
        Long collegeId = telemetry.getCollegeId() != null ? telemetry.getCollegeId() : 1L;

        // Low latency broadcast to all players in the room
        messagingTemplate.convertAndSend("/topic/rally/" + collegeId + "/" + telemetry.getRoomId() + "/telemetry", telemetry);
    }

    public synchronized FinishEvent recordFinish(FinishEvent event) {
        Long collegeId = event.getCollegeId() != null ? event.getCollegeId() : 1L;
        var rooms = collegeRooms.get(collegeId);
        RoomStateInternal room = (rooms != null && event.getRoomId() != null)
                ? rooms.get(event.getRoomId())
                : null;

        boolean isMultiplayerRace = !event.isSolo() && room != null && room.players.size() >= MIN_PLAYERS_TO_START;
        int rank;
        if (isMultiplayerRace) {
            // Prevent duplicate finish submissions by the same player in the same multiplayer room
            if (event.getPlayerId() != null && !event.getPlayerId().isBlank()) {
                for (FinishEvent existing : room.finishes) {
                    if (event.getPlayerId().equals(existing.getPlayerId())) {
                        return existing;
                    }
                }
            }
            rank = room.finishes.size() + 1;
            room.finishes.add(event);
            if (room.finishes.size() >= room.players.size()) {
                room.status = "FINISHED";
            }
        } else {
            // Solo practice / non-multiplayer: keep finish position for UI display, award 0 leaderboard points
            rank = event.getRank() > 0 ? event.getRank() : 1;
            if (room != null) {
                room.finishes.add(event);
                room.status = "FINISHED";
            }
        }

        event.setRank(rank);

        // Top 3 only earn points in actual Multiplayer (2+ real players); Solo earns 0 points
        int points = isMultiplayerRace ? calculatePointsForRank(rank) : 0;
        event.setPointsAwarded(points);

        String branch = (event.getBranch() != null && !event.getBranch().isBlank())
                ? event.getBranch().trim()
                : "CSE-1";
        event.setBranch(branch);

        if (!isMultiplayerRace) {
            log.info("[Rally] Solo/non-multiplayer finish for {} ({}) rank #{}: 0 points awarded.",
                    event.getPlayerName(), branch, rank);
            return event;
        }

        collegeBranchPoints.putIfAbsent(collegeId, new ConcurrentHashMap<>());
        collegeBranchWins.putIfAbsent(collegeId, new ConcurrentHashMap<>());

        String prevTopBranch = null;
        if (notificationService != null && points > 0) {
            try {
                LeaderboardResponse beforeBoard = getLeaderboard(collegeId);
                if (beforeBoard.getStandings() != null && !beforeBoard.getStandings().isEmpty()) {
                    prevTopBranch = beforeBoard.getStandings().get(0).getBranch();
                }
            } catch (Exception ignored) {}
        }

        int totalBranchPoints = 0;
        Optional<Section> secOpt = sectionRepository.findByCollegeIdAndNameIgnoreCase(collegeId, branch);
        if (secOpt.isPresent()) {
            Section sec = secOpt.get();
            branch = sec.getName();
            event.setBranch(branch);
            if (points > 0) {
                sec.setRallyPoints(sec.getRallyPoints() + points);
                if (rank == 1) {
                    sec.setRallyWins(sec.getRallyWins() + 1);
                }
                sectionRepository.save(sec);
            }
            totalBranchPoints = sec.getRallyPoints();
            collegeBranchPoints.get(collegeId).put(branch, new AtomicInteger(sec.getRallyPoints()));
            collegeBranchWins.get(collegeId).put(branch, new AtomicInteger(sec.getRallyWins()));
        } else {
            collegeBranchPoints.get(collegeId).putIfAbsent(branch, new AtomicInteger(0));
            collegeBranchWins.get(collegeId).putIfAbsent(branch, new AtomicInteger(0));
            if (points > 0) {
                totalBranchPoints = collegeBranchPoints.get(collegeId).get(branch).addAndGet(points);
                if (rank == 1) {
                    collegeBranchWins.get(collegeId).get(branch).incrementAndGet();
                }
            } else {
                totalBranchPoints = collegeBranchPoints.get(collegeId).get(branch).get();
            }
        }

        // Store in recent finishes for college
        recentFinishes.putIfAbsent(collegeId, new CopyOnWriteArrayList<>());
        List<FinishEvent> recents = recentFinishes.get(collegeId);
        recents.add(0, event);
        if (recents.size() > 15) recents.remove(recents.size() - 1);

        // Persist points to database user if applicable
        if (points > 0) {
            try {
                Optional<User> userOpt = Optional.empty();
                String lookupName = event.getPlayerName();
                if (lookupName != null && !lookupName.isBlank()) {
                    userOpt = userRepository.findByGhostNameAndCollegeId(lookupName, collegeId);
                    if (userOpt.isEmpty()) {
                        userOpt = userRepository.findByCollegeId(collegeId).stream()
                                .filter(u -> u.getRealName() != null && u.getRealName().equalsIgnoreCase(lookupName.trim()))
                                .findFirst();
                    }
                }
                userOpt.ifPresent(u -> {
                    u.setWarPoints(u.getWarPoints() + points);
                    userRepository.save(u);
                });
            } catch (Exception e) {
                log.warn("[Rally] Could not persist war points to DB user: {}", e.getMessage());
            }
        }

        // Broadcast race finish event & updated community leaderboard
        if (room != null) {
            messagingTemplate.convertAndSend("/topic/rally/" + collegeId + "/" + room.roomId + "/finish", event);
        }
        broadcastLeaderboard(collegeId);

        if (notificationService != null && points > 0) {
            String topBranch = branch;
            int topPoints = totalBranchPoints;
            boolean topChanged = false;
            try {
                LeaderboardResponse afterBoard = getLeaderboard(collegeId);
                if (afterBoard.getStandings() != null && !afterBoard.getStandings().isEmpty()) {
                    BranchStanding leader = afterBoard.getStandings().get(0);
                    if (leader.getBranch() != null && !leader.getBranch().isBlank()) {
                        topBranch = leader.getBranch();
                        topPoints = leader.getPoints();
                        topChanged = prevTopBranch != null && !topBranch.equalsIgnoreCase(prevTopBranch);
                    }
                }
            } catch (Exception ignored) {}
            notificationService.notifyRallySectionPoints(
                    collegeId, branch, points, rank, event.getPlayerName(), totalBranchPoints,
                    topBranch, topPoints, topChanged);
        }

        log.info("[Rally] Race finish: #{} {} ({}) +{} pts! Total for {}: {}",
                rank, event.getPlayerName(), branch, points, branch, totalBranchPoints);

        return event;
    }

    public boolean notifySoloStarted(Long collegeId, Long actorUserId, String playerName, String branchName) {
        if (notificationService == null || collegeId == null || actorUserId == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long prev = lastSoloNotifyAtMs.get(actorUserId);
        if (prev != null && (now - prev) < SOLO_NOTIFY_COOLDOWN_MS) {
            return false;
        }
        lastSoloNotifyAtMs.put(actorUserId, now);
        notificationService.notifyRallySoloStarted(collegeId, actorUserId, playerName, branchName);
        return true;
    }

    public LeaderboardResponse getLeaderboard(Long collegeId) {
        if (collegeId == null) collegeId = 1L;
        collegeBranchPoints.putIfAbsent(collegeId, new ConcurrentHashMap<>());
        collegeBranchWins.putIfAbsent(collegeId, new ConcurrentHashMap<>());

        var bPoints = collegeBranchPoints.get(collegeId);
        var bWins = collegeBranchWins.get(collegeId);

        // Dynamically load ALL sections for this college from DB (including any added from Admin)
        Map<String, int[]> merged = new LinkedHashMap<>();
        Map<String, String> canonicalUpperToName = new HashMap<>();
        List<Section> dbSections = sectionRepository.findByCollegeId(collegeId);
        if (dbSections != null) {
            for (Section s : dbSections) {
                if (s.getName() == null || s.getName().isBlank()) continue;
                String name = s.getName().trim();
                canonicalUpperToName.putIfAbsent(name.toUpperCase(), name);
                merged.put(name, new int[]{s.getRallyPoints(), s.getRallyWins()});
            }
        }

        // Include any branches recorded in-memory that do not have a matching DB section row
        bPoints.forEach((branchName, ptsAtomic) -> {
            if (branchName == null || branchName.isBlank()) return;
            String upper = branchName.trim().toUpperCase();
            if (!canonicalUpperToName.containsKey(upper)) {
                int wins = bWins.getOrDefault(branchName, new AtomicInteger(0)).get();
                merged.put(branchName, new int[]{ptsAtomic.get(), wins});
            }
        });

        int maxPoints = merged.values().stream()
                .mapToInt(v -> v[0])
                .max()
                .orElse(0);

        List<BranchStanding> standings = merged.entrySet().stream()
                .map(e -> {
                    int pts = e.getValue()[0];
                    int wins = e.getValue()[1];
                    int percentage = maxPoints > 0 ? Math.min(100, Math.round((pts * 100.0f) / maxPoints)) : 0;
                    return BranchStanding.builder()
                            .branch(e.getKey())
                            .points(pts)
                            .percentage(percentage)
                            .wins(wins)
                            .build();
                })
                .sorted((a, b) -> {
                    int cmp = Integer.compare(b.getPoints(), a.getPoints());
                    if (cmp != 0) return cmp;
                    cmp = Integer.compare(b.getWins(), a.getWins());
                    if (cmp != 0) return cmp;
                    return String.valueOf(a.getBranch()).compareToIgnoreCase(String.valueOf(b.getBranch()));
                })
                .collect(Collectors.toList());

        String leader = !standings.isEmpty() ? standings.get(0).getBranch() : "";

        return LeaderboardResponse.builder()
                .collegeId(collegeId)
                .standings(standings)
                .leadingBranch(leader)
                .targetPoints(0) // 0 indicates unlimited cumulative scoring
                .unlimited(true)
                .recentFinishes(recentFinishes.getOrDefault(collegeId, Collections.emptyList()))
                .build();
    }

    private void broadcastRoomState(RoomStateInternal room) {
        RoomState state = buildRoomState(room);
        messagingTemplate.convertAndSend("/topic/rally/" + room.collegeId + "/" + room.roomId + "/status", state);
    }

    public void broadcastLeaderboard(Long collegeId) {
        LeaderboardResponse lb = getLeaderboard(collegeId);
        messagingTemplate.convertAndSend("/topic/rally/" + collegeId + "/leaderboard", lb);
    }

    private RoomState buildRoomState(RoomStateInternal room) {
        String msg;
        if (room.players.size() < MIN_PLAYERS_TO_START) {
            msg = "Waiting for opponents... (At least 2 players required to start race)";
        } else if (room.status.equals("COUNTDOWN")) {
            msg = "Race starts in " + room.countdown + "s!";
        } else if (room.status.equals("RACING")) {
            msg = "RACE IN PROGRESS!";
        } else {
            msg = "Race Completed";
        }

        List<PlayerInfo> orderedPlayers = new ArrayList<>(room.players.values());
        orderedPlayers.sort(Comparator.comparingInt(PlayerInfo::getGridSlot));

        return RoomState.builder()
                .roomId(room.roomId)
                .collegeId(room.collegeId)
                .status(room.status)
                .countdown(room.countdown)
                .playerCount(orderedPlayers.size())
                .players(orderedPlayers)
                .message(msg)
                .build();
    }
}
