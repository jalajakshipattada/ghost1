package com.ghostcommunity.backend.service;

import com.ghostcommunity.backend.payload.ChatResponsePayload;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Shared server-enforced helper for Time Capsule parsing, masking, and privacy-safe previews.
 * Ensures secret capsule content is stripped for non-senders until server UTC time >= unlockAt
 * and never exposes real identities in Community or Ghost chats.
 */
public final class TimeCapsuleHelper {

    public static final String CAPSULE_TYPE = "CAPSULE";
    private static final long MAX_FUTURE_DAYS = 366;

    private TimeCapsuleHelper() {}

    public static Instant parseAndValidateUnlockAt(String rawUnlockAt) {
        if (rawUnlockAt == null || rawUnlockAt.isBlank()) {
            return null;
        }
        String trimmed = rawUnlockAt.trim();
        Instant parsed;
        try {
            parsed = Instant.parse(trimmed);
        } catch (Exception ignored) {
            try {
                parsed = OffsetDateTime.parse(trimmed).toInstant();
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid unlockAt timestamp format. Expected ISO-8601 UTC.");
            }
        }
        Instant now = Instant.now();
        if (parsed.isBefore(now.plusSeconds(5))) {
            throw new IllegalArgumentException("Capsule unlock time must be in the future.");
        }
        if (parsed.isAfter(now.plus(Duration.ofDays(MAX_FUTURE_DAYS)))) {
            throw new IllegalArgumentException("Capsule unlock time must be within 1 year.");
        }
        return parsed;
    }

    public static String sanitizeTitle(String rawTitle) {
        if (rawTitle == null) return null;
        String clean = rawTitle.replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return null;
        return clean.length() > 160 ? clean.substring(0, 157) + "..." : clean;
    }

    public static boolean isLockedForAll(Instant unlockAt, Instant now) {
        Instant ref = now != null ? now : Instant.now();
        return unlockAt != null && ref.isBefore(unlockAt);
    }

    public static boolean isLockedForViewer(Instant unlockAt, Long authorId, Long viewerId, Instant now) {
        if (!isLockedForAll(unlockAt, now)) {
            return false;
        }
        return viewerId == null || authorId == null || !viewerId.equals(authorId);
    }

    public static String normalizeMediaType(String messageType) {
        if (messageType == null || messageType.isBlank()) return "TEXT";
        return messageType.trim().toUpperCase(Locale.ROOT);
    }

    public static void applyCapsuleToBuilder(
            ChatResponsePayload.ChatResponsePayloadBuilder builder,
            Instant unlockAt,
            String capsuleTitle,
            String realContent,
            String realMessageType,
            Long authorId,
            Long viewerId,
            Instant now
    ) {
        String normType = normalizeMediaType(realMessageType);
        if (unlockAt == null) {
            builder.content(realContent)
                    .messageType(normType)
                    .isCapsule(false)
                    .isLocked(false);
            return;
        }
        Instant ref = now != null ? now : Instant.now();
        boolean lockedForAll = isLockedForAll(unlockAt, ref);
        boolean lockedForViewer = isLockedForViewer(unlockAt, authorId, viewerId, ref);

        builder.isCapsule(true)
                .isLocked(lockedForViewer)
                .capsuleLockedForOthers(lockedForAll)
                .unlockAt(unlockAt)
                .capsuleTitle(capsuleTitle)
                .capsuleMediaType(normType)
                .serverTime(ref);

        if (lockedForViewer) {
            builder.content("").messageType(CAPSULE_TYPE);
        } else {
            builder.content(realContent).messageType(normType);
        }
    }

    public static String formatMediaNoun(String capsuleMediaType) {
        String type = normalizeMediaType(capsuleMediaType);
        return switch (type) {
            case "VIDEO" -> "Video Capsule";
            case "AUDIO", "VOICE" -> "Voice Capsule";
            case "IMAGE" -> "Photo Capsule";
            default -> "Time Capsule";
        };
    }

    public static String formatCapsuleHintSnippet(String capsuleMediaType, String capsuleTitle, Instant unlockAt) {
        String noun = formatMediaNoun(capsuleMediaType);
        String cleanTitle = sanitizeTitle(capsuleTitle);
        String countdownHint = formatTimeUntil(unlockAt, Instant.now());
        StringBuilder sb = new StringBuilder(noun);
        if (countdownHint != null && !countdownHint.isEmpty()) {
            sb.append(" • Unlocks ").append(countdownHint);
        }
        if (cleanTitle != null && !cleanTitle.isEmpty()) {
            sb.append(" • \"").append(cleanTitle).append("\"");
        }
        return sb.toString();
    }

    public static String formatTimeUntil(Instant unlockAt, Instant now) {
        if (unlockAt == null) return "";
        long sec = Duration.between(now != null ? now : Instant.now(), unlockAt).getSeconds();
        if (sec <= 0) return "soon";
        if (sec < 60) return "in " + sec + "s";
        long mins = (sec + 59) / 60;
        if (mins < 60) return "in " + mins + " min";
        long hours = mins / 60;
        if (hours < 24) return "in " + hours + "h " + (mins % 60 > 0 ? (mins % 60) + "m" : "").trim();
        long days = hours / 24;
        if (days <= 7) return "in " + days + "d";
        return "on " + DateTimeFormatter.ofPattern("MMM d, HH:mm 'UTC'").withZone(ZoneOffset.UTC).format(unlockAt);
    }
}
