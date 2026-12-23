package com.ghostcommunity.backend.service;

import com.ghostcommunity.backend.model.DirectMessage;
import com.ghostcommunity.backend.model.Message;
import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.payload.ChatResponsePayload;
import java.util.Map;
import java.util.Optional;

/**
 * Resolves and formats quoted-reply metadata for Community, Direct, and Ghost chats
 * while enforcing per-channel identity privacy rules (Ghost Name in Community/Ghost,
 * Real Name in Direct).
 */
public final class ChatReplyHelper {

    private ChatReplyHelper() {}

    public record ResolvedReply(
            Long messageId,
            String sender,
            String preview,
            String type
    ) {}

    public static Long parseReplyId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            long parsed = Long.parseLong(raw.trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static ResolvedReply resolveSectionReply(
            Optional<Message> targetOpt,
            Long collegeId,
            Long sectionId,
            Long fallbackId,
            String fallbackSender,
            String fallbackPreview,
            String fallbackType
    ) {
        if (targetOpt != null && targetOpt.isPresent()) {
            Message target = targetOpt.get();
            boolean sameCollege = target.getCollege() != null
                    && collegeId != null
                    && collegeId.equals(target.getCollege().getId());
            boolean sameSection = sectionId == null
                    ? target.getDestinationSection() == null
                    : (target.getDestinationSection() != null && sectionId.equals(target.getDestinationSection().getId()));
            if (sameCollege && sameSection) {
                User targetAuthor = target.getAuthor();
                String senderName = resolveSectionSenderName(targetAuthor);
                boolean locked = TimeCapsuleHelper.isLockedForAll(target.getUnlockAt(), java.time.Instant.now());
                String msgType = locked ? TimeCapsuleHelper.CAPSULE_TYPE : normalizeType(target.getMessageType());
                String preview = locked ? "\u23F3 Time Capsule" : formatPreview(target.getContent(), msgType);
                return new ResolvedReply(
                        target.getId(),
                        truncate(senderName, 120),
                        preview,
                        msgType
                );
            }
        }
        return sanitizeFallback(fallbackId, fallbackSender, fallbackPreview, fallbackType);
    }

    public static ResolvedReply resolveDirectReply(
            Optional<DirectMessage> targetOpt,
            Long userIdA,
            Long userIdB,
            boolean isGhostMode,
            Long fallbackId,
            String fallbackSender,
            String fallbackPreview,
            String fallbackType
    ) {
        if (targetOpt != null && targetOpt.isPresent()) {
            DirectMessage target = targetOpt.get();
            Long sId = target.getSender() != null ? target.getSender().getId() : null;
            Long rId = target.getReceiver() != null ? target.getReceiver().getId() : null;
            boolean belongsToPair = sId != null && rId != null
                    && ((sId.equals(userIdA) && rId.equals(userIdB)) || (sId.equals(userIdB) && rId.equals(userIdA)));
            if (belongsToPair) {
                String senderName = resolveDmDisplayName(target.getSender(), isGhostMode);
                boolean locked = TimeCapsuleHelper.isLockedForAll(target.getUnlockAt(), java.time.Instant.now());
                String msgType = locked ? TimeCapsuleHelper.CAPSULE_TYPE : normalizeType(target.getMessageType());
                String preview = locked ? "\u23F3 Time Capsule" : formatPreview(target.getContent(), msgType);
                return new ResolvedReply(
                        target.getId(),
                        truncate(senderName, 120),
                        preview,
                        msgType
                );
            }
        }
        return sanitizeFallback(fallbackId, fallbackSender, fallbackPreview, fallbackType);
    }

    public static String resolveSectionSenderName(User author) {
        if (author == null) return "Ghost";
        if (author.isAdmin()) return "Campus Admin";
        String ghost = author.getGhostName();
        return (ghost != null && !ghost.isBlank()) ? ghost.trim() : "Ghost";
    }

    public static String resolveDmDisplayName(User user, boolean isGhostMode) {
        if (user == null) return "Ghost";
        String ghost = (user.getGhostName() != null && !user.getGhostName().isBlank()) ? user.getGhostName().trim() : "Ghost";
        if (isGhostMode) return ghost;
        String real = user.getRealName();
        if (real != null && !real.isBlank() && !real.equalsIgnoreCase("Student")) {
            return real.trim();
        }
        return ghost;
    }

    /**
     * Resolves canonical threadKey ("DIRECT", "G2G", or "G2R_<initiatorId>_<targetId>")
     * while verifying any supplied G2R key belongs strictly to {myId, partnerId}.
     */
    public static String resolveDmThreadKey(String mode, String rawThreadKey, Long myId, Long partnerId) {
        if (!"GHOST".equalsIgnoreCase(mode)) {
            return "DIRECT";
        }
        if (rawThreadKey == null || rawThreadKey.isBlank()) {
            return "G2G";
        }
        String trimmed = rawThreadKey.trim().toUpperCase();
        if ("G2G".equals(trimmed)) {
            return "G2G";
        }
        if ("G2R".equals(trimmed)) {
            if (myId != null && partnerId != null) {
                return "G2R_" + myId + "_" + partnerId;
            }
            return "G2G";
        }
        if (trimmed.startsWith("G2R_")) {
            String[] parts = trimmed.split("_");
            if (parts.length == 3 && myId != null && partnerId != null) {
                try {
                    long initId = Long.parseLong(parts[1]);
                    long tgtId = Long.parseLong(parts[2]);
                    boolean matchesPair = (initId == myId && tgtId == partnerId)
                            || (initId == partnerId && tgtId == myId);
                    if (matchesPair) {
                        return "G2R_" + initId + "_" + tgtId;
                    }
                } catch (NumberFormatException ignored) {}
            }
        }
        return "G2G";
    }

    public static String normalizeDmThreadKey(String chatMode, String storedThreadKey) {
        if (!"GHOST".equalsIgnoreCase(chatMode)) {
            return "DIRECT";
        }
        if (storedThreadKey == null || storedThreadKey.isBlank()) {
            return "G2G";
        }
        return storedThreadKey.trim().toUpperCase();
    }

    /**
     * Returns true iff [threadKey] is a Ghost-to-Real thread initiated by [viewerId]
     * specifically targeting [targetId]'s known real profile.
     */
    public static boolean isInitiatorViewingTarget(String threadKey, Long viewerId, Long targetId) {
        if (threadKey == null || viewerId == null || targetId == null) {
            return false;
        }
        String upper = threadKey.trim().toUpperCase();
        if (!upper.startsWith("G2R_")) {
            return false;
        }
        String[] parts = upper.split("_");
        if (parts.length != 3) {
            return false;
        }
        try {
            long initId = Long.parseLong(parts[1]);
            long tgtId = Long.parseLong(parts[2]);
            return initId == viewerId && tgtId == targetId;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    /**
     * Resolves how [sender] appears to [viewerId] in channel ([mode], [threadKey]):
     * - DIRECT -> Real Name
     * - G2R where viewerId initiated targeting sender -> sender's Real Name (never leaks sender's Ghost Name)
     * - Otherwise GHOST -> sender's Ghost Name (never leaks sender's Real Name)
     */
    public static String resolveDmDisplayNameForViewer(User sender, Long viewerId, String mode, String threadKey) {
        boolean isGhost = "GHOST".equalsIgnoreCase(mode);
        if (!isGhost) {
            return resolveDmDisplayName(sender, false);
        }
        if (sender != null && sender.getId() != null && isInitiatorViewingTarget(threadKey, viewerId, sender.getId())) {
            return resolveDmDisplayName(sender, false);
        }
        return resolveDmDisplayName(sender, true);
    }

    /**
     * Enriches a history response item with stored reply metadata, refreshing the quoted
     * sender name from the live referenced message if present in the fetched history map
     * so profile name updates reflect on quoted replies too.
     */
    public static void applySectionReplyToBuilder(
            ChatResponsePayload.ChatResponsePayloadBuilder builder,
            Message message,
            Map<Long, Message> byId
    ) {
        if (message == null || (message.getReplyToMessageId() == null && message.getReplyToPreview() == null)) {
            return;
        }
        String sender = message.getReplyToSender();
        String preview = message.getReplyToPreview();
        String type = message.getReplyToType();
        if (message.getReplyToMessageId() != null && byId != null) {
            Message original = byId.get(message.getReplyToMessageId());
            if (original != null) {
                sender = resolveSectionSenderName(original.getAuthor());
                boolean locked = TimeCapsuleHelper.isLockedForAll(original.getUnlockAt(), java.time.Instant.now());
                type = locked ? TimeCapsuleHelper.CAPSULE_TYPE : normalizeType(original.getMessageType());
                preview = locked ? "\u23F3 Time Capsule" : formatPreview(original.getContent(), type);
            }
        }
        builder.replyToMessageId(message.getReplyToMessageId())
               .replyToSender(sender)
               .replyToPreview(preview)
               .replyToType(type);
    }

    public static void applyDirectReplyToBuilder(
            ChatResponsePayload.ChatResponsePayloadBuilder builder,
            DirectMessage dm,
            boolean isGhostMode,
            Map<Long, DirectMessage> byId
    ) {
        applyDirectReplyToBuilder(builder, dm, isGhostMode, byId, null, null);
    }

    public static void applyDirectReplyToBuilder(
            ChatResponsePayload.ChatResponsePayloadBuilder builder,
            DirectMessage dm,
            boolean isGhostMode,
            Map<Long, DirectMessage> byId,
            Long viewerId,
            String threadKey
    ) {
        if (dm == null || (dm.getReplyToMessageId() == null && dm.getReplyToPreview() == null)) {
            return;
        }
        String sender = dm.getReplyToSender();
        String preview = dm.getReplyToPreview();
        String type = dm.getReplyToType();
        if (dm.getReplyToMessageId() != null && byId != null) {
            DirectMessage original = byId.get(dm.getReplyToMessageId());
            if (original != null) {
                sender = resolveDmDisplayNameForViewer(
                        original.getSender(),
                        viewerId,
                        isGhostMode ? "GHOST" : "DIRECT",
                        threadKey
                );
                boolean locked = TimeCapsuleHelper.isLockedForAll(original.getUnlockAt(), java.time.Instant.now());
                type = locked ? TimeCapsuleHelper.CAPSULE_TYPE : normalizeType(original.getMessageType());
                preview = locked ? "\u23F3 Time Capsule" : formatPreview(original.getContent(), type);
            }
        }
        builder.replyToMessageId(dm.getReplyToMessageId())
               .replyToSender(sender)
               .replyToPreview(preview)
               .replyToType(type);
    }

    public static String formatPreview(String content, String messageType) {
        String type = normalizeType(messageType);
        if ("IMAGE".equals(type)) return "\uD83D\uDCF7 Photo";
        if ("VIDEO".equals(type)) return "\uD83C\uDFA5 Video";
        if ("AUDIO".equals(type) || "VOICE".equals(type)) return "\uD83C\uDFA4 Voice note";
        if ("STICKER".equals(type)) return "\uD83E\uDE75 Sticker";
        if ("CAPSULE".equals(type)) return "\u23F3 Time Capsule";
        if ("STORY".equals(type) || (content != null && content.startsWith("[STORY]"))) {
            String t = extractJsonStringField(content, "title");
            return t != null && !t.isBlank() ? "\uD83D\uDCD6 " + truncate(t, 110) : "\uD83D\uDCD6 Weird Story";
        }
        if ("POST_SHARE".equals(type) || (content != null && content.contains("[POST_SHARE]"))) {
            return "\uD83D\uDD01 Shared post";
        }
        if ("POLL".equals(type) || (content != null && content.startsWith("[POLL]"))) {
            String q = extractPollQuestion(content);
            return q != null && !q.isBlank() ? "\uD83D\uDCCA " + truncate(q, 110) : "\uD83D\uDCCA Poll";
        }
        if (content == null || content.isBlank()) return "Message";
        String cleaned = content.replaceAll("\\[REPLY:\\d+]", "").replaceAll("\\s+", " ").trim();
        return cleaned.isEmpty() ? "Message" : truncate(cleaned, 140);
    }

    private static ResolvedReply sanitizeFallback(
            Long fallbackId,
            String fallbackSender,
            String fallbackPreview,
            String fallbackType
    ) {
        boolean hasAny = fallbackId != null
                || (fallbackPreview != null && !fallbackPreview.isBlank())
                || (fallbackSender != null && !fallbackSender.isBlank());
        if (!hasAny) {
            return new ResolvedReply(null, null, null, null);
        }
        String normType = fallbackType != null && !fallbackType.isBlank() ? normalizeType(fallbackType) : "TEXT";
        String cleanSender = (fallbackSender != null && !fallbackSender.isBlank())
                ? truncate(fallbackSender.replaceAll("\\s+", " ").trim(), 120)
                : null;
        String cleanPreview = (fallbackPreview != null && !fallbackPreview.isBlank())
                ? truncate(fallbackPreview.replaceAll("\\s+", " ").trim(), 140)
                : formatPreview(null, normType);
        return new ResolvedReply(fallbackId, cleanSender, cleanPreview, normType);
    }

    private static String extractPollQuestion(String content) {
        return extractJsonStringField(content, "q");
    }

    private static String extractJsonStringField(String content, String key) {
        if (content == null || key == null) return null;
        String marker = "\"" + key + "\":\"";
        int qIdx = content.indexOf(marker);
        if (qIdx == -1) return null;
        int start = qIdx + marker.length();
        int end = content.indexOf("\"", start);
        if (end <= start) return null;
        return content.substring(start, end).replace("\\\"", "\"").trim();
    }

    private static String normalizeType(String messageType) {
        if (messageType == null || messageType.isBlank()) return "TEXT";
        return messageType.trim().toUpperCase();
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) return null;
        if (s.length() <= maxLen) return s;
        return s.substring(0, Math.max(0, maxLen - 3)) + "...";
    }
}
