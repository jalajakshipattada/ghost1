package com.ghostcommunity.backend.pub.service;

import com.ghostcommunity.backend.pub.payload.PubPayloads.PubProximityStateDto;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.BiPredicate;

/**
 * Spatial connected-components clustering for Ghost Pub proximity chat (~2 ft gap).
 * Uses entry/exit hysteresis to avoid flickering, preserves cluster IDs when a 3rd player joins,
 * isolates opposite-side groups, enforces a 10s walk-away grace period, and respects user blocks.
 */
@Service
public class ProximityClusterService {

    /** ~2.5 ft edge-to-edge gap between two 0.36m-radius avatars. */
    public static final double ENTER_RADIUS = 1.45;
    /** Hysteresis exit radius to prevent boundary jitter. */
    public static final double EXIT_RADIUS = 2.25;
    public static final long GRACE_DURATION_MS = 10_000L;

    public record ClusterRecomputeResult(
            Map<Long, Set<Long>> clustersByIdMembers,
            Map<Long, String> userToActiveCluster,
            Map<Long, PubProximityStateDto> changedStates
    ) {}

    public ClusterRecomputeResult recompute(
            Long collegeId,
            Collection<PubRoomEngine.PubPlayerState> allPlayers,
            Set<String> activeEdges,
            Map<String, Set<Long>> prevClusters,
            Map<Long, PubRoomEngine.PubPlayerState> byId,
            long nowMs,
            java.util.concurrent.atomic.AtomicLong clusterSeq,
            BiPredicate<Long, Long> isBlockedPair) {

        List<PubRoomEngine.PubPlayerState> standing = new ArrayList<>();
        for (PubRoomEngine.PubPlayerState p : allPlayers) {
            if (p.seatId == null) {
                standing.add(p);
            }
        }

        // 1. Update hysteresis edges (skipping any blocked pair)
        Map<Long, List<Long>> adj = new HashMap<>();
        Set<String> nextEdges = new HashSet<>();

        for (int i = 0; i < standing.size(); i++) {
            for (int j = i + 1; j < standing.size(); j++) {
                PubRoomEngine.PubPlayerState a = standing.get(i);
                PubRoomEngine.PubPlayerState b = standing.get(j);
                if (isBlockedPair.test(a.userId, b.userId)) {
                    continue;
                }
                String edgeKey = Math.min(a.userId, b.userId) + ":" + Math.max(a.userId, b.userId);
                double dist = Math.hypot(a.x - b.x, a.z - b.z);
                boolean wasLinked = activeEdges.contains(edgeKey);
                boolean linked = dist <= ENTER_RADIUS || (wasLinked && dist <= EXIT_RADIUS);
                if (linked) {
                    nextEdges.add(edgeKey);
                    adj.computeIfAbsent(a.userId, k -> new ArrayList<>()).add(b.userId);
                    adj.computeIfAbsent(b.userId, k -> new ArrayList<>()).add(a.userId);
                }
            }
        }
        activeEdges.clear();
        activeEdges.addAll(nextEdges);

        // 2. Find connected components of size >= 2
        List<Set<Long>> components = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        for (Long startId : adj.keySet()) {
            if (!visited.add(startId)) continue;
            Set<Long> comp = new LinkedHashSet<>();
            Deque<Long> q = new ArrayDeque<>();
            q.add(startId);
            while (!q.isEmpty()) {
                Long cur = q.poll();
                comp.add(cur);
                for (Long nb : adj.getOrDefault(cur, List.of())) {
                    if (visited.add(nb)) {
                        q.add(nb);
                    }
                }
            }
            if (comp.size() >= 2) {
                components.add(comp);
            }
        }

        // 3. Assign stable cluster IDs (preserve previous ID when a 3rd user joins or someone leaves)
        Map<String, Set<Long>> nextClusters = new LinkedHashMap<>();
        Set<String> usedPrevIds = new HashSet<>();
        Map<Long, String> userToActiveCluster = new LinkedHashMap<>();

        // Sort largest components first so main existing conversations retain their lineage ID
        components.sort((c1, c2) -> Integer.compare(c2.size(), c1.size()));
        for (Set<Long> comp : components) {
            String bestPrevId = null;
            int bestOverlap = 0;
            for (Map.Entry<String, Set<Long>> prev : prevClusters.entrySet()) {
                if (usedPrevIds.contains(prev.getKey())) continue;
                int overlap = 0;
                for (Long uid : comp) {
                    if (prev.getValue().contains(uid)) overlap++;
                }
                if (overlap > bestOverlap) {
                    bestOverlap = overlap;
                    bestPrevId = prev.getKey();
                }
            }
            String clusterId = bestPrevId != null
                    ? bestPrevId
                    : ("prox_" + collegeId + "_" + clusterSeq.incrementAndGet());
            if (bestPrevId != null) {
                usedPrevIds.add(bestPrevId);
            }
            nextClusters.put(clusterId, comp);
            for (Long uid : comp) {
                userToActiveCluster.put(uid, clusterId);
            }
        }

        prevClusters.clear();
        prevClusters.putAll(nextClusters);

        // 4. Build per-user state transitions (ACTIVE, 10s GRACE, NONE)
        Map<Long, PubProximityStateDto> changedStates = new LinkedHashMap<>();
        for (PubRoomEngine.PubPlayerState p : allPlayers) {
            String activeClusterId = p.seatId == null ? userToActiveCluster.get(p.userId) : null;
            PubProximityStateDto nextDto;

            if (activeClusterId != null) {
                Set<Long> members = nextClusters.getOrDefault(activeClusterId, Set.of());
                List<String> peers = new ArrayList<>();
                for (Long mid : members) {
                    if (!mid.equals(p.userId)) {
                        PubRoomEngine.PubPlayerState peer = byId.get(mid);
                        if (peer != null) {
                            peers.add(peer.ghostName);
                        }
                    }
                }
                p.activeClusterId = activeClusterId;
                p.lastClusterId = activeClusterId;
                p.graceUntilMs = 0L;
                p.lastGracePeers = List.copyOf(peers);

                nextDto = PubProximityStateDto.builder()
                        .clusterId(activeClusterId)
                        .status("ACTIVE")
                        .graceSecondsLeft(0)
                        .memberCount(members.size())
                        .peerGhostNames(peers)
                        .build();
            } else {
                // Transition from ACTIVE -> GRACE (10s) when walking out of range
                if (p.activeClusterId != null && p.seatId == null) {
                    p.graceUntilMs = nowMs + GRACE_DURATION_MS;
                }
                p.activeClusterId = null;

                if (p.seatId == null && p.lastClusterId != null && p.graceUntilMs > nowMs) {
                    int secLeft = (int) Math.max(1L, (p.graceUntilMs - nowMs + 999L) / 1000L);
                    nextDto = PubProximityStateDto.builder()
                            .clusterId(p.lastClusterId)
                            .status("GRACE")
                            .graceSecondsLeft(secLeft)
                            .memberCount(1 + p.lastGracePeers.size())
                            .peerGhostNames(p.lastGracePeers)
                            .build();
                } else {
                    p.graceUntilMs = 0L;
                    nextDto = PubProximityStateDto.builder()
                            .clusterId(null)
                            .status("NONE")
                            .graceSecondsLeft(0)
                            .memberCount(0)
                            .peerGhostNames(List.of())
                            .build();
                }
            }

            if (!Objects.equals(nextDto, p.lastSentProximity)) {
                p.lastSentProximity = nextDto;
                changedStates.put(p.userId, nextDto);
            }
        }

        return new ClusterRecomputeResult(Map.of(), userToActiveCluster, changedStates);
    }
}
