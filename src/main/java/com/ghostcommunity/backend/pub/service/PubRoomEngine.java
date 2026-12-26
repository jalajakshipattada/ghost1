package com.ghostcommunity.backend.pub.service;

import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.pub.config.PubScheduleConfig;
import com.ghostcommunity.backend.pub.model.PubAvatarProfile;
import com.ghostcommunity.backend.pub.payload.PubPayloads.*;
import com.ghostcommunity.backend.pub.repository.PubAvatarProfileRepository;
import com.ghostcommunity.backend.repository.BlockRepository;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Authoritative per-college Ghost Pub room state manager.
 * Enforces:
 * - Strict per-college room isolation
 * - 15-minute hourly open windows (:00 to :15)
 * - Atomic 20-player maximum capacity + immediate re-entry when someone leaves early
 * - Isolated proximity clustering (~2 ft) & per-user queue chat routing
 * - Ghost Name ONLY (never exposes realName or email)
 */
@Slf4j
@Service
public class PubRoomEngine {

    private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    private static final Set<String> ALLOWED_HAIR = Set.of("beanie", "wolfcut", "pompadour", "ponytail", "cap", "fade");
    private static final Set<String> ALLOWED_OUTFIT = Set.of("ghost_hoodie", "bomber_tech", "varsity_jacket", "denim_vest", "street_tee");
    private static final Set<String> ALLOWED_ACCESSORY = Set.of("none", "headphones", "glasses", "chain");
    private static final Set<String> ALLOWED_ANIMS = Set.of("idle", "walk", "wave", "sit", "kneel_rose", "dance_1", "dance_2", "dance_3");
    private static final Set<String> ALLOWED_DRINKS = Set.of("none", "espresso", "mojito", "cyber_berry", "ghost_fizz");
    // 4 x 5-seat Round Tables (20 total seats) inside cozy compact hall
    private static final double[][] TABLE_CENTERS = {{5.0, 2.0}, {-4.8, 2.4}, {0.2, -2.6}, {0.2, 3.6}};
    private static final double SEAT_RADIUS = 1.48;
    private static final double STAND_RADIUS = 2.08;
    private static final double BAR_X = -7.0;
    private static final double BAR_Z = -4.2;
    private static final long ROSE_GLOBAL_COOLDOWN_MS = 15_000L;
    private static final long ROSE_TARGET_COOLDOWN_MS = 60_000L;
    private static final long CELEBRATE_COOLDOWN_MS = 10_000L;

    private final PubAvatarProfileRepository avatarRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private final Clock pubClock;
    private final ProximityClusterService proximityClusterService;
    private final BlockRepository blockRepository;

    private final ConcurrentHashMap<Long, PubRoomState> collegeRooms = new ConcurrentHashMap<>();

    @Autowired
    public PubRoomEngine(
            PubAvatarProfileRepository avatarRepository,
            SimpMessagingTemplate messagingTemplate,
            Clock pubClock,
            ProximityClusterService proximityClusterService,
            @Autowired(required = false) BlockRepository blockRepository) {
        this.avatarRepository = avatarRepository;
        this.messagingTemplate = messagingTemplate;
        this.pubClock = pubClock;
        this.proximityClusterService = proximityClusterService != null ? proximityClusterService : new ProximityClusterService();
        this.blockRepository = blockRepository;
    }

    public PubRoomEngine(
            PubAvatarProfileRepository avatarRepository,
            SimpMessagingTemplate messagingTemplate,
            Clock pubClock) {
        this(avatarRepository, messagingTemplate, pubClock, new ProximityClusterService(), null);
    }

    public static String resolveGenderOnly(User user) {
        if (user == null || user.getGender() == null) {
            return "MALE";
        }
        return "FEMALE".equalsIgnoreCase(user.getGender().trim()) ? "FEMALE" : "MALE";
    }

    public static String resolveGhostNameOnly(User user) {
        if (user == null) {
            return "Ghost";
        }
        String ghost = user.getGhostName();
        if (ghost != null && !ghost.isBlank()) {
            return ghost.trim();
        }
        long idPart = user.getId() != null ? Math.abs(user.getId()) % 9000L : 0L;
        return "Ghost#" + (1000L + idPart);
    }

    public PubStatusDto getStatus(Long collegeId, boolean userWaitlisted) {
        PubRoomState room = getOrCreateRoom(collegeId);
        synchronized (room.lock) {
            ZonedDateTime now = ZonedDateTime.now(pubClock);
            pruneIfWindowClosedLocked(room, now);
            return buildStatusLocked(room, now, userWaitlisted);
        }
    }

    public PubJoinResultDto tryJoin(User user) {
        Long collegeId = requireCollegeId(user);
        PubRoomState room = getOrCreateRoom(collegeId);
        PubAvatarDto avatarDto = getOrCreateAvatarDto(user.getId());
        String ghostName = resolveGhostNameOnly(user);
        String gender = resolveGenderOnly(user);

        PubStatusDto broadcastStatus = null;
        PubJoinResultDto result;

        synchronized (room.lock) {
            ZonedDateTime now = ZonedDateTime.now(pubClock);
            pruneIfWindowClosedLocked(room, now);

            WindowTiming timing = computeWindow(now);
            if (!timing.open) {
                PubStatusDto status = buildStatusLocked(room, now, false);
                return PubJoinResultDto.builder()
                        .allowed(false)
                        .reason("CLOSED")
                        .message("Ghost Pub opens for 15 minutes every hour. Next open in " + formatDuration(timing.secondsUntilNextOpen) + ".")
                        .myGhostName(ghostName)
                        .myGender(gender)
                        .myAvatar(avatarDto)
                        .status(status)
                        .players(List.of())
                        .build();
            }

            boolean alreadyInside = room.players.containsKey(user.getId());
            if (!alreadyInside && room.players.size() >= PubScheduleConfig.MAX_CAPACITY) {
                PubStatusDto status = buildStatusLocked(room, now, false);
                return PubJoinResultDto.builder()
                        .allowed(false)
                        .reason("FULL")
                        .message("Pub is Full (20/20)! If a spot opens or next hour begins in " + formatDuration(timing.secondsUntilNextOpen) + ", tap Notify Me.")
                        .myGhostName(ghostName)
                        .myGender(gender)
                        .myAvatar(avatarDto)
                        .status(status)
                        .players(List.of())
                        .build();
            }

            if (!alreadyInside) {
                int slotIdx = room.players.size();
                // Spread spawn around center lounge so 20 avatars never stack on one spot
                double spawnX = ((slotIdx % 5) - 2) * 0.85;
                double spawnZ = 0.8 + (slotIdx / 5) * 0.75;
                PubPlayerState player = new PubPlayerState(
                        user.getId(),
                        user.getEmail(),
                        "p_" + user.getId(),
                        ghostName,
                        gender,
                        avatarDto,
                        spawnX,
                        spawnZ,
                        0.0,
                        "idle",
                        null,
                        null
                );
                player.blockedIds = loadBlockedSet(user.getId());
                room.players.put(user.getId(), player);
                room.dirty = true;
            } else {
                // Refresh ghostName/gender/avatar on seamless reconnect without consuming an extra slot
                PubPlayerState existing = room.players.get(user.getId());
                existing.principalUsername = user.getEmail();
                existing.ghostName = ghostName;
                existing.gender = gender;
                existing.avatar = avatarDto;
                existing.blockedIds = loadBlockedSet(user.getId());
            }

            broadcastStatus = buildStatusLocked(room, now, false);
            List<PubPlayerSummaryDto> roster = room.players.values().stream()
                    .map(PubPlayerState::toSummaryDto)
                    .toList();

            result = PubJoinResultDto.builder()
                    .allowed(true)
                    .reason("JOINED")
                    .message("Welcome to Ghost Pub!")
                    .myPlayerKey("p_" + user.getId())
                    .myGhostName(ghostName)
                    .myGender(gender)
                    .myAvatar(avatarDto)
                    .status(broadcastStatus)
                    .players(roster)
                    .build();
        }

        if (broadcastStatus != null) {
            broadcastRoomStatus(collegeId, broadcastStatus);
            PubPlayerSummaryDto joinedPlayer = result.getPlayers().stream()
                    .filter(p -> p.getPlayerKey().equals(result.getMyPlayerKey()))
                    .findFirst().orElse(null);
            if (joinedPlayer != null) {
                safeConvertAndSend("/topic/pub/" + collegeId + "/events", Map.of(
                        "type", "PLAYER_JOINED",
                        "player", joinedPlayer
                ));
            }
        }
        return result;
    }

    /**
     * Removes player atomically and immediately frees their slot (e.g. 20 -> 19)
     * so waiting students on Communities can enter right away.
     */
    public PubStatusDto leaveRoom(Long collegeId, Long userId) {
        if (collegeId == null || userId == null) {
            return null;
        }
        PubRoomState room = getOrCreateRoom(collegeId);
        PubStatusDto status;
        boolean removed;
        Integer freedSeatId = null;

        synchronized (room.lock) {
            PubPlayerState existing = room.players.remove(userId);
            removed = existing != null;
            if (existing != null && existing.seatId != null) {
                freedSeatId = existing.seatId;
                room.occupiedSeats.remove(existing.seatId);
            }
            room.dirty = room.dirty || removed;
            ZonedDateTime now = ZonedDateTime.now(pubClock);
            pruneIfWindowClosedLocked(room, now);
            status = buildStatusLocked(room, now, false);
        }

        if (removed) {
            broadcastRoomStatus(collegeId, status);
            safeConvertAndSend("/topic/pub/" + collegeId + "/events", Map.of(
                    "type", "PLAYER_LEFT",
                    "playerKey", "p_" + userId
            ));
            if (freedSeatId != null) {
                notifyTableMembers(collegeId, (freedSeatId / 5) + 1);
            }
        }
        return status;
    }

    public void updatePlayerMovement(Long collegeId, Long userId, PubMoveDto move) {
        if (collegeId == null || userId == null || move == null) {
            return;
        }
        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return;
        }
        synchronized (room.lock) {
            ZonedDateTime now = ZonedDateTime.now(pubClock);
            pruneIfWindowClosedLocked(room, now);
            PubPlayerState player = room.players.get(userId);
            if (player == null) {
                return;
            }
            if (player.seatId != null) {
                // Seated avatars cannot walk away until standing up cleanly
                return;
            }
            // Clamp strictly inside cozy horizontal pub perimeter (24m x 17m) & quantize to 2 decimals
            double cx = Math.max(-11.8, Math.min(11.8, move.getX()));
            double cz = Math.max(-8.2, Math.min(8.2, move.getZ()));
            player.x = Math.round(cx * 100.0) / 100.0;
            player.z = Math.round(cz * 100.0) / 100.0;
            player.yaw = Math.round(move.getYaw() * 100.0) / 100.0;
            String rawAnim = move.getAnimState() != null ? move.getAnimState().trim().toLowerCase() : "idle";
            player.animState = ALLOWED_ANIMS.contains(rawAnim) ? rawAnim : "idle";
            room.dirty = true;
        }
    }

    public void broadcastDirtyRoomSnapshots() {
        long nowMs = pubClock.millis();
        ZonedDateTime now = ZonedDateTime.now(pubClock);
        for (Map.Entry<Long, PubRoomState> entry : collegeRooms.entrySet()) {
            Long collegeId = entry.getKey();
            PubRoomState room = entry.getValue();
            PubRoomSnapshotDto snapshot = null;
            Map<PubPlayerState, PubProximityStateDto> proxUpdates = Collections.emptyMap();

            synchronized (room.lock) {
                pruneIfWindowClosedLocked(room, now);
                if (room.players.isEmpty()) {
                    room.dirty = false;
                    room.proximityEdges.clear();
                    room.activeClusters.clear();
                    continue;
                }
                if (room.dirty || (nowMs - room.lastSnapshotMs >= 2000L)) {
                    room.dirty = false;
                    room.lastSnapshotMs = nowMs;
                    List<PubPlayerSummaryDto> list = room.players.values().stream()
                            .map(PubPlayerState::toSummaryDto)
                            .toList();
                    snapshot = PubRoomSnapshotDto.builder()
                            .collegeId(collegeId)
                            .activeCount(list.size())
                            .serverTimestampMs(nowMs)
                            .players(list)
                            .build();
                }

                // Recompute ~2 ft proximity clusters and 10s grace timers
                var proxRes = proximityClusterService.recompute(
                        collegeId,
                        room.players.values(),
                        room.proximityEdges,
                        room.activeClusters,
                        room.players,
                        nowMs,
                        room.clusterSeq,
                        (a, b) -> isBlockedEitherWayLocked(room, a, b)
                );
                if (!proxRes.changedStates().isEmpty()) {
                    proxUpdates = new LinkedHashMap<>();
                    for (Map.Entry<Long, PubProximityStateDto> pe : proxRes.changedStates().entrySet()) {
                        PubPlayerState target = room.players.get(pe.getKey());
                        if (target != null) {
                            proxUpdates.put(target, pe.getValue());
                        }
                    }
                }
            }

            if (snapshot != null) {
                safeConvertAndSend("/topic/pub/" + collegeId + "/state", snapshot);
            }
            for (Map.Entry<PubPlayerState, PubProximityStateDto> pe : proxUpdates.entrySet()) {
                sendToPlayerQueue(pe.getKey(), "/queue/pub/proximity", pe.getValue());
            }
        }
    }

    /**
     * Routes a proximity chat message ONLY to players currently standing inside the same
     * isolated proximity cluster, strictly excluding blocked pairs and exposing only ghostName.
     */
    public boolean sendProximityChat(Long collegeId, Long senderId, PubChatSendDto req) {
        if (collegeId == null || senderId == null || req == null || req.getContent() == null) {
            return false;
        }
        String cleanText = req.getContent().trim().replaceAll("\\s+", " ");
        if (cleanText.isEmpty()) {
            return false;
        }
        if (cleanText.length() > 400) {
            cleanText = cleanText.substring(0, 400);
        }

        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return false;
        }

        long nowMs = pubClock.millis();
        PubChatMessageDto outMsg;
        List<PubPlayerState> recipients = new ArrayList<>();

        synchronized (room.lock) {
            ZonedDateTime now = ZonedDateTime.now(pubClock);
            pruneIfWindowClosedLocked(room, now);

            PubPlayerState sender = room.players.get(senderId);
            if (sender == null || sender.seatId != null || sender.activeClusterId == null) {
                return false;
            }
            // Rate limit: max 5 messages per 4-second window
            if (!sender.allowChatSend(nowMs)) {
                return false;
            }

            Set<Long> clusterMembers = room.activeClusters.get(sender.activeClusterId);
            if (clusterMembers == null || clusterMembers.size() < 2) {
                return false;
            }

            outMsg = PubChatMessageDto.builder()
                    .messageId(UUID.randomUUID().toString())
                    .clusterId(sender.activeClusterId)
                    .scope("PROXIMITY")
                    .senderPlayerKey(sender.playerKey)
                    .senderGhostName(sender.ghostName)
                    .content(cleanText)
                    .sentAtMs(nowMs)
                    .build();

            for (Long memberId : clusterMembers) {
                if (!memberId.equals(senderId) && isBlockedEitherWayLocked(room, senderId, memberId)) {
                    continue;
                }
                PubPlayerState recipient = room.players.get(memberId);
                if (recipient != null) {
                    recipients.add(recipient);
                }
            }
        }

        for (PubPlayerState recipient : recipients) {
            sendToPlayerQueue(recipient, "/queue/pub/chat", outMsg);
        }
        return !recipients.isEmpty();
    }

    /**
     * Atomically claims one of the 5 seats around round table 1 or 2.
     * Excludes the player from proximity chat and opens independent table chat.
     */
    public boolean sitAtTable(Long collegeId, Long userId, PubSitRequestDto req) {
        if (collegeId == null || userId == null || req == null) {
            return false;
        }
        int tableId = req.getTableId();
        if (tableId < 1 || tableId > TABLE_CENTERS.length) {
            return false;
        }
        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return false;
        }

        Integer oldTableId = null;
        synchronized (room.lock) {
            ZonedDateTime now = ZonedDateTime.now(pubClock);
            pruneIfWindowClosedLocked(room, now);
            PubPlayerState player = room.players.get(userId);
            if (player == null) {
                return false;
            }
            double tx = TABLE_CENTERS[tableId - 1][0];
            double tz = TABLE_CENTERS[tableId - 1][1];
            if (player.seatId == null && Math.hypot(player.x - tx, player.z - tz) > 4.2) {
                sendNotice(player, "Walk closer to Table #" + tableId + " to sit");
                return false;
            }

            if (player.seatId != null) {
                oldTableId = (player.seatId / 5) + 1;
                room.occupiedSeats.remove(player.seatId);
                player.seatId = null;
            }

            int baseSeat = (tableId - 1) * 5;
            Integer chosenIdx = null;
            if (req.getSeatIndex() != null && req.getSeatIndex() >= 0 && req.getSeatIndex() < 5) {
                int candidate = baseSeat + req.getSeatIndex();
                if (!room.occupiedSeats.containsKey(candidate)) {
                    chosenIdx = req.getSeatIndex();
                }
            }
            if (chosenIdx == null) {
                for (int idx = 0; idx < 5; idx++) {
                    if (!room.occupiedSeats.containsKey(baseSeat + idx)) {
                        chosenIdx = idx;
                        break;
                    }
                }
            }
            if (chosenIdx == null) {
                sendNotice(player, "Table #" + tableId + " is full (5/5 seats taken)");
                return false;
            }

            int globalSeatId = baseSeat + chosenIdx;
            room.occupiedSeats.put(globalSeatId, userId);
            double angle = (chosenIdx / 5.0) * Math.PI * 2.0;
            double sx = tx + Math.cos(angle) * SEAT_RADIUS;
            double sz = tz + Math.sin(angle) * SEAT_RADIUS;

            player.seatId = globalSeatId;
            player.x = Math.round(sx * 100.0) / 100.0;
            player.z = Math.round(sz * 100.0) / 100.0;
            player.yaw = Math.round(Math.atan2(tx - sx, tz - sz) * 100.0) / 100.0;
            player.animState = "sit";
            player.activeClusterId = null;
            player.graceUntilMs = 0L;
            room.dirty = true;
        }

        if (oldTableId != null && oldTableId != tableId) {
            notifyTableMembers(collegeId, oldTableId);
        }
        notifyTableMembers(collegeId, tableId);
        return true;
    }

    public boolean standUp(Long collegeId, Long userId) {
        if (collegeId == null || userId == null) {
            return false;
        }
        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return false;
        }

        PubPlayerState player;
        Integer prevTableId = null;
        synchronized (room.lock) {
            player = room.players.get(userId);
            if (player == null || player.seatId == null) {
                return false;
            }
            int globalSeatId = player.seatId;
            int tableIdx = globalSeatId / 5;
            int seatIdx = globalSeatId % 5;
            prevTableId = tableIdx + 1;

            room.occupiedSeats.remove(globalSeatId);
            double tx = TABLE_CENTERS[tableIdx][0];
            double tz = TABLE_CENTERS[tableIdx][1];
            double angle = (seatIdx / 5.0) * Math.PI * 2.0;
            player.seatId = null;
            player.x = Math.round((tx + Math.cos(angle) * STAND_RADIUS) * 100.0) / 100.0;
            player.z = Math.round((tz + Math.sin(angle) * STAND_RADIUS) * 100.0) / 100.0;
            player.animState = "idle";
            room.dirty = true;
        }

        sendToPlayerQueue(player, "/queue/pub/table-state", PubTableStateDto.builder()
                .seated(false)
                .tableId(null)
                .seatIndex(null)
                .seatedCount(0)
                .peerGhostNames(List.of())
                .build());
        notifyTableMembers(collegeId, prevTableId);
        return true;
    }

    public boolean sendTableChat(Long collegeId, Long senderId, PubChatSendDto req) {
        if (collegeId == null || senderId == null || req == null || req.getContent() == null) {
            return false;
        }
        String cleanText = req.getContent().trim().replaceAll("\\s+", " ");
        if (cleanText.isEmpty()) {
            return false;
        }
        if (cleanText.length() > 400) {
            cleanText = cleanText.substring(0, 400);
        }

        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return false;
        }

        long nowMs = pubClock.millis();
        PubChatMessageDto outMsg;
        List<PubPlayerState> recipients = new ArrayList<>();

        synchronized (room.lock) {
            ZonedDateTime now = ZonedDateTime.now(pubClock);
            pruneIfWindowClosedLocked(room, now);
            PubPlayerState sender = room.players.get(senderId);
            if (sender == null || sender.seatId == null || !sender.allowChatSend(nowMs)) {
                return false;
            }
            int tableId = (sender.seatId / 5) + 1;

            outMsg = PubChatMessageDto.builder()
                    .messageId(UUID.randomUUID().toString())
                    .clusterId("table_" + collegeId + "_" + tableId)
                    .scope("TABLE")
                    .tableId(tableId)
                    .senderPlayerKey(sender.playerKey)
                    .senderGhostName(sender.ghostName)
                    .content(cleanText)
                    .sentAtMs(nowMs)
                    .build();

            for (PubPlayerState p : room.players.values()) {
                if (p.seatId != null && ((p.seatId / 5) + 1) == tableId) {
                    if (!p.userId.equals(senderId) && isBlockedEitherWayLocked(room, senderId, p.userId)) {
                        continue;
                    }
                    recipients.add(p);
                }
            }
        }

        for (PubPlayerState recipient : recipients) {
            sendToPlayerQueue(recipient, "/queue/pub/table-chat", outMsg);
        }
        return !recipients.isEmpty();
    }

    public boolean orderDrink(Long collegeId, Long userId, PubDrinkRequestDto req) {
        if (collegeId == null || userId == null || req == null || req.getDrinkId() == null) {
            return false;
        }
        String drinkId = req.getDrinkId().trim().toLowerCase();
        if (!ALLOWED_DRINKS.contains(drinkId)) {
            return false;
        }
        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return false;
        }

        PubPlayerState player;
        synchronized (room.lock) {
            player = room.players.get(userId);
            if (player == null) {
                return false;
            }
            if (!"none".equals(drinkId) && Math.hypot(player.x - BAR_X, player.z - BAR_Z) > 4.8) {
                sendNotice(player, "Walk up to the Bar Counter to order drinks");
                return false;
            }
            player.heldDrink = "none".equals(drinkId) ? null : drinkId;
            room.dirty = true;
        }

        if (!"none".equals(drinkId)) {
            safeConvertAndSend("/topic/pub/" + collegeId + "/events", Map.of(
                    "type", "DRINK_SERVED",
                    "playerKey", player.playerKey,
                    "ghostName", player.ghostName,
                    "drinkId", drinkId
            ));
        }
        return true;
    }

    public boolean offerRose(Long collegeId, Long senderId, PubRoseOfferRequestDto req) {
        if (collegeId == null || senderId == null || req == null || req.getTargetPlayerKey() == null) {
            return false;
        }
        Long targetId = parsePlayerId(req.getTargetPlayerKey());
        if (targetId == null || targetId.equals(senderId)) {
            return false;
        }
        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return false;
        }

        long nowMs = pubClock.millis();
        PubPlayerState sender;
        PubPlayerState target;
        String offerId;

        synchronized (room.lock) {
            sender = room.players.get(senderId);
            target = room.players.get(targetId);
            if (sender == null || target == null) {
                return false;
            }
            if (isBlockedEitherWayLocked(room, senderId, targetId)) {
                return false;
            }
            if (target.avatar != null && !target.avatar.isAllowRoses()) {
                sendNotice(sender, "@" + target.ghostName + " has Rose offers turned off");
                return false;
            }
            if (Math.hypot(sender.x - target.x, sender.z - target.z) > 2.4) {
                sendNotice(sender, "Move closer (~2 ft) to offer a Rose");
                return false;
            }
            if (nowMs - sender.lastRoseGlobalMs < ROSE_GLOBAL_COOLDOWN_MS) {
                long rem = (ROSE_GLOBAL_COOLDOWN_MS - (nowMs - sender.lastRoseGlobalMs) + 999L) / 1000L;
                sendNotice(sender, "Rose cooldown: wait " + rem + "s");
                return false;
            }
            Long lastTargetMs = sender.roseTargetCooldowns.get(targetId);
            if (lastTargetMs != null && nowMs - lastTargetMs < ROSE_TARGET_COOLDOWN_MS) {
                long rem = (ROSE_TARGET_COOLDOWN_MS - (nowMs - lastTargetMs) + 999L) / 1000L;
                sendNotice(sender, "Wait " + rem + "s before offering @" + target.ghostName + " again");
                return false;
            }

            sender.lastRoseGlobalMs = nowMs;
            sender.roseTargetCooldowns.put(targetId, nowMs);
            sender.yaw = Math.round(Math.atan2(target.x - sender.x, target.z - sender.z) * 100.0) / 100.0;
            sender.animState = "kneel_rose";
            room.dirty = true;

            offerId = UUID.randomUUID().toString();
            room.pendingRoses.put(offerId, new PendingRoseOffer(offerId, senderId, targetId, nowMs + 30_000L));
        }

        sendToPlayerQueue(target, "/queue/pub/rose", PubRoseOfferDto.builder()
                .offerId(offerId)
                .fromPlayerKey(sender.playerKey)
                .fromGhostName(sender.ghostName)
                .build());
        safeConvertAndSend("/topic/pub/" + collegeId + "/events", Map.of(
                "type", "ROSE_KNEEL",
                "fromPlayerKey", sender.playerKey,
                "fromGhostName", sender.ghostName,
                "targetPlayerKey", target.playerKey,
                "targetGhostName", target.ghostName
        ));
        return true;
    }

    public boolean respondRose(Long collegeId, Long responderId, PubRoseRespondDto req) {
        if (collegeId == null || responderId == null || req == null || req.getOfferId() == null) {
            return false;
        }
        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return false;
        }
        long nowMs = pubClock.millis();
        PubPlayerState sender;
        PubPlayerState responder;

        synchronized (room.lock) {
            PendingRoseOffer offer = room.pendingRoses.get(req.getOfferId());
            if (offer == null || !offer.targetId.equals(responderId)) {
                return false;
            }
            room.pendingRoses.remove(req.getOfferId());
            if (offer.expiresAtMs < nowMs) {
                return false;
            }
            sender = room.players.get(offer.senderId);
            responder = room.players.get(responderId);
            if (sender != null && "kneel_rose".equals(sender.animState)) {
                sender.animState = "idle";
                room.dirty = true;
            }
        }

        if (responder != null && sender != null) {
            if (req.isAccepted()) {
                sendNotice(sender, "@" + responder.ghostName + " accepted your Rose!");
                sendNotice(responder, "You accepted @" + sender.ghostName + "'s Rose!");
                safeConvertAndSend("/topic/pub/" + collegeId + "/events", Map.of(
                        "type", "ROSE_ACCEPTED",
                        "fromGhostName", sender.ghostName,
                        "toGhostName", responder.ghostName,
                        "x", responder.x,
                        "z", responder.z
                ));
            } else {
                sendNotice(sender, "@" + responder.ghostName + " declined the Rose.");
            }
        }
        return true;
    }

    public boolean triggerCelebration(Long collegeId, Long userId) {
        if (collegeId == null || userId == null) {
            return false;
        }
        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) {
            return false;
        }
        long nowMs = pubClock.millis();
        PubPlayerState player;
        synchronized (room.lock) {
            player = room.players.get(userId);
            if (player == null) {
                return false;
            }
            if (nowMs - player.lastCelebrateMs < CELEBRATE_COOLDOWN_MS) {
                long rem = (CELEBRATE_COOLDOWN_MS - (nowMs - player.lastCelebrateMs) + 999L) / 1000L;
                sendNotice(player, "Celebration cooldown: " + rem + "s");
                return false;
            }
            player.lastCelebrateMs = nowMs;
        }

        safeConvertAndSend("/topic/pub/" + collegeId + "/events", Map.of(
                "type", "CELEBRATION",
                "playerKey", player.playerKey,
                "ghostName", player.ghostName,
                "x", player.x,
                "z", player.z
        ));
        return true;
    }

    private void notifyTableMembers(Long collegeId, int tableId) {
        PubRoomState room = collegeRooms.get(collegeId);
        if (room == null) return;
        List<PubPlayerState> seatedAtTable = new ArrayList<>();
        synchronized (room.lock) {
            for (PubPlayerState p : room.players.values()) {
                if (p.seatId != null && ((p.seatId / 5) + 1) == tableId) {
                    seatedAtTable.add(p);
                }
            }
        }
        for (PubPlayerState p : seatedAtTable) {
            List<String> peers = seatedAtTable.stream()
                    .filter(other -> !other.userId.equals(p.userId))
                    .map(other -> other.ghostName)
                    .toList();
            sendToPlayerQueue(p, "/queue/pub/table-state", PubTableStateDto.builder()
                    .seated(true)
                    .tableId(tableId)
                    .seatIndex(p.seatId % 5)
                    .seatedCount(seatedAtTable.size())
                    .peerGhostNames(peers)
                    .build());
        }
    }

    private void sendNotice(PubPlayerState player, String message) {
        sendToPlayerQueue(player, "/queue/pub/notice", Map.of("message", message));
    }

    private static Long parsePlayerId(String playerKey) {
        if (playerKey == null || !playerKey.startsWith("p_")) {
            return null;
        }
        try {
            return Long.parseLong(playerKey.substring(2));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public PubAvatarDto getOrCreateAvatarDto(Long userId) {
        PubAvatarProfile profile = avatarRepository.findById(userId)
                .orElseGet(() -> PubAvatarProfile.defaultForUser(userId));
        return PubAvatarDto.fromEntity(profile);
    }

    public PubAvatarDto saveAvatar(Long userId, PubAvatarDto req) {
        PubAvatarProfile profile = avatarRepository.findById(userId)
                .orElseGet(() -> PubAvatarProfile.defaultForUser(userId));

        if (req != null) {
            if (req.getHairStyle() != null && ALLOWED_HAIR.contains(req.getHairStyle().trim().toLowerCase())) {
                profile.setHairStyle(req.getHairStyle().trim().toLowerCase());
            }
            if (req.getOutfitStyle() != null && ALLOWED_OUTFIT.contains(req.getOutfitStyle().trim().toLowerCase())) {
                profile.setOutfitStyle(req.getOutfitStyle().trim().toLowerCase());
            }
            if (req.getAccessory() != null && ALLOWED_ACCESSORY.contains(req.getAccessory().trim().toLowerCase())) {
                profile.setAccessory(req.getAccessory().trim().toLowerCase());
            }
            if (isValidHex(req.getPrimaryColorHex())) {
                profile.setPrimaryColorHex(req.getPrimaryColorHex().toUpperCase());
            }
            if (isValidHex(req.getAccentColorHex())) {
                profile.setAccentColorHex(req.getAccentColorHex().toUpperCase());
            }
            if (isValidHex(req.getSkinToneHex())) {
                profile.setSkinToneHex(req.getSkinToneHex().toUpperCase());
            }
            profile.setAllowRoses(req.isAllowRoses());
        }

        PubAvatarProfile saved = avatarRepository.save(profile);
        PubAvatarDto updatedDto = PubAvatarDto.fromEntity(saved);

        // Update live avatar in any room the user is currently standing in
        for (PubRoomState room : collegeRooms.values()) {
            synchronized (room.lock) {
                PubPlayerState live = room.players.get(userId);
                if (live != null) {
                    live.avatar = updatedDto;
                }
            }
        }
        return updatedDto;
    }

    public void closeAllRoomsAndNotify() {
        ZonedDateTime now = ZonedDateTime.now(pubClock);
        for (Map.Entry<Long, PubRoomState> entry : collegeRooms.entrySet()) {
            Long collegeId = entry.getKey();
            PubRoomState room = entry.getValue();
            PubStatusDto status;
            synchronized (room.lock) {
                clearRoomStateLocked(room);
                status = buildStatusLocked(room, now, false);
            }
            broadcastRoomStatus(collegeId, status);
            safeConvertAndSend("/topic/pub/" + collegeId + "/events", Map.of(
                    "type", "PUB_CLOSED",
                    "message", "Doors closed for this hour. Next opening in " + formatDuration(status.getSecondsUntilNextOpen()) + "!"
            ));
        }
    }

    public void broadcastLastCallForOpenRooms() {
        ZonedDateTime now = ZonedDateTime.now(pubClock);
        for (Map.Entry<Long, PubRoomState> entry : collegeRooms.entrySet()) {
            Long collegeId = entry.getKey();
            PubRoomState room = entry.getValue();
            PubStatusDto status;
            synchronized (room.lock) {
                status = buildStatusLocked(room, now, false);
            }
            if (status.isOpen()) {
                broadcastRoomStatus(collegeId, status);
                safeConvertAndSend("/topic/pub/" + collegeId + "/events", Map.of(
                        "type", "LAST_CALL",
                        "secondsLeft", status.getSecondsUntilClose(),
                        "message", "Last Call! Ghost Pub closes in 60 seconds!"
                ));
            }
        }
    }

    public void broadcastRoomStatus(Long collegeId, PubStatusDto status) {
        safeConvertAndSend("/topic/pub/" + collegeId + "/status", status);
    }

    public Set<Long> getTrackedCollegeIds() {
        return new HashSet<>(collegeRooms.keySet());
    }

    public WindowTiming getCurrentWindowTiming() {
        return computeWindow(ZonedDateTime.now(pubClock));
    }

    private PubRoomState getOrCreateRoom(Long collegeId) {
        return collegeRooms.computeIfAbsent(collegeId, PubRoomState::new);
    }

    private void pruneIfWindowClosedLocked(PubRoomState room, ZonedDateTime now) {
        if (!computeWindow(now).open && (!room.players.isEmpty() || !room.occupiedSeats.isEmpty())) {
            clearRoomStateLocked(room);
        }
    }

    private void clearRoomStateLocked(PubRoomState room) {
        room.players.clear();
        room.occupiedSeats.clear();
        room.pendingRoses.clear();
        room.proximityEdges.clear();
        room.activeClusters.clear();
    }

    private PubStatusDto buildStatusLocked(PubRoomState room, ZonedDateTime now, boolean userWaitlisted) {
        WindowTiming timing = computeWindow(now);
        int count = timing.open ? room.players.size() : 0;
        boolean full = timing.open && count >= PubScheduleConfig.MAX_CAPACITY;
        String state = !timing.open ? "CLOSED" : (full ? "FULL" : "OPEN");

        return PubStatusDto.builder()
                .collegeId(room.collegeId)
                .state(state)
                .open(timing.open)
                .full(full)
                .lastCall(timing.lastCall)
                .activeCount(count)
                .maxCapacity(PubScheduleConfig.MAX_CAPACITY)
                .secondsUntilClose(timing.secondsUntilClose)
                .secondsUntilNextOpen(timing.secondsUntilNextOpen)
                .nextOpenAtIso(timing.nextOpenAt.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                .userWaitlisted(userWaitlisted)
                .build();
    }

    private WindowTiming computeWindow(ZonedDateTime now) {
        ZonedDateTime hourStart = now.truncatedTo(ChronoUnit.HOURS);
        ZonedDateTime nextHourOpen = hourStart.plusHours(1);

        // TEMP TEST BYPASS: 15-minute hourly restriction commented out so Ghost Pub can be tested anytime.
        // ZonedDateTime windowClose = hourStart.plusMinutes(PubScheduleConfig.OPEN_DURATION_MINUTES);
        // boolean isOpen = !now.isBefore(hourStart) && now.isBefore(windowClose);
        // long secClose = isOpen ? Math.max(0L, Duration.between(now, windowClose).getSeconds()) : 0L;
        // long secNextOpen = Math.max(0L, Duration.between(now, nextHourOpen).getSeconds());
        // boolean isLastCall = isOpen && now.getMinute() >= PubScheduleConfig.LAST_CALL_MINUTE;
        boolean isOpen = true;
        long secClose = 900L;
        long secNextOpen = 60L;
        boolean isLastCall = false;

        return new WindowTiming(isOpen, isLastCall, secClose, secNextOpen, nextHourOpen);
    }

    private void safeConvertAndSend(String destination, Object payload) {
        try {
            messagingTemplate.convertAndSend(destination, payload);
        } catch (Exception e) {
            log.debug("[Pub] STOMP send skipped for {}: {}", destination, e.getMessage());
        }
    }

    private void sendToPlayerQueue(PubPlayerState player, String queueDest, Object payload) {
        if (player == null || player.principalUsername == null || player.principalUsername.isBlank()) {
            return;
        }
        try {
            messagingTemplate.convertAndSendToUser(player.principalUsername, queueDest, payload);
        } catch (Exception e) {
            log.debug("[Pub] Private STOMP send skipped for {}: {}", player.playerKey, e.getMessage());
        }
    }

    private Set<Long> loadBlockedSet(Long userId) {
        if (blockRepository == null || userId == null) {
            return Collections.emptySet();
        }
        try {
            List<Long> ids = blockRepository.findBlockedIdsByBlockerId(userId);
            return ids != null ? new HashSet<>(ids) : Collections.emptySet();
        } catch (Exception e) {
            return Collections.emptySet();
        }
    }

    private boolean isBlockedEitherWayLocked(PubRoomState room, Long a, Long b) {
        PubPlayerState pa = room.players.get(a);
        PubPlayerState pb = room.players.get(b);
        return (pa != null && pa.blockedIds.contains(b)) || (pb != null && pb.blockedIds.contains(a));
    }

    private static Long requireCollegeId(User user) {
        if (user == null || user.getCollege() == null || user.getCollege().getId() == null) {
            throw new IllegalStateException("College verification is required to enter Ghost Pub");
        }
        return user.getCollege().getId();
    }

    private static boolean isValidHex(String hex) {
        return hex != null && HEX_COLOR.matcher(hex.trim()).matches();
    }

    private static String formatDuration(long seconds) {
        long mins = seconds / 60;
        long secs = seconds % 60;
        return mins > 0 ? String.format("%dm %02ds", mins, secs) : (secs + "s");
    }

    public record WindowTiming(
            boolean open,
            boolean lastCall,
            long secondsUntilClose,
            long secondsUntilNextOpen,
            ZonedDateTime nextOpenAt
    ) {}

    @Getter
    public static class PubRoomState {
        private final Long collegeId;
        private final Object lock = new Object();
        private final Map<Long, PubPlayerState> players = new LinkedHashMap<>();
        final Map<Integer, Long> occupiedSeats = new HashMap<>();
        final Map<String, PendingRoseOffer> pendingRoses = new HashMap<>();
        final Set<String> proximityEdges = new HashSet<>();
        final Map<String, Set<Long>> activeClusters = new LinkedHashMap<>();
        final AtomicLong clusterSeq = new AtomicLong(0L);
        boolean dirty = false;
        long lastSnapshotMs = 0L;

        public PubRoomState(Long collegeId) {
            this.collegeId = collegeId;
        }
    }

    static class PendingRoseOffer {
        final String offerId;
        final Long senderId;
        final Long targetId;
        final long expiresAtMs;

        PendingRoseOffer(String offerId, Long senderId, Long targetId, long expiresAtMs) {
            this.offerId = offerId;
            this.senderId = senderId;
            this.targetId = targetId;
            this.expiresAtMs = expiresAtMs;
        }
    }

    static class PubPlayerState {
        final Long userId;
        String principalUsername;
        final String playerKey;
        String ghostName;
        String gender;
        PubAvatarDto avatar;
        double x;
        double z;
        double yaw;
        String animState;
        Integer seatId;
        String heldDrink;
        Set<Long> blockedIds = Collections.emptySet();
        String activeClusterId;
        String lastClusterId;
        long graceUntilMs;
        List<String> lastGracePeers = List.of();
        PubProximityStateDto lastSentProximity;
        final Deque<Long> recentChatTimestamps = new ArrayDeque<>();
        long lastRoseGlobalMs = 0L;
        final Map<Long, Long> roseTargetCooldowns = new HashMap<>();
        long lastCelebrateMs = 0L;

        PubPlayerState(Long userId, String principalUsername, String playerKey, String ghostName, String gender,
                       PubAvatarDto avatar, double x, double z, double yaw, String animState, Integer seatId, String heldDrink) {
            this.userId = userId;
            this.principalUsername = principalUsername;
            this.playerKey = playerKey;
            this.ghostName = ghostName;
            this.gender = gender;
            this.avatar = avatar;
            this.x = x;
            this.z = z;
            this.yaw = yaw;
            this.animState = animState;
            this.seatId = seatId;
            this.heldDrink = heldDrink;
        }

        boolean allowChatSend(long nowMs) {
            while (!recentChatTimestamps.isEmpty() && nowMs - recentChatTimestamps.peekFirst() > 4000L) {
                recentChatTimestamps.pollFirst();
            }
            if (recentChatTimestamps.size() >= 5) {
                return false;
            }
            recentChatTimestamps.addLast(nowMs);
            return true;
        }

        PubPlayerSummaryDto toSummaryDto() {
            return PubPlayerSummaryDto.builder()
                    .playerKey(playerKey)
                    .ghostName(ghostName)
                    .gender(gender)
                    .avatar(avatar)
                    .x(x)
                    .z(z)
                    .yaw(yaw)
                    .animState(animState)
                    .seatId(seatId)
                    .heldDrink(heldDrink)
                    .build();
        }
    }
}
