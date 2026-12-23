package com.ghostcommunity.backend.repository;

import com.ghostcommunity.backend.model.DirectMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface DirectMessageRepository extends JpaRepository<DirectMessage, Long> {
    @Query("SELECT m FROM DirectMessage m WHERE " +
           "(((m.sender.id = :user1 AND m.receiver.id = :user2 AND (m.deletedBySender = false OR m.deletedBySender IS NULL)) OR " +
           "(m.sender.id = :user2 AND m.receiver.id = :user1 AND (m.deletedByReceiver = false OR m.deletedByReceiver IS NULL)))) " +
           "AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = UPPER(:mode) ORDER BY m.createdAt ASC")
    List<DirectMessage> findChatHistoryByMode(@Param("user1") Long user1, @Param("user2") Long user2, @Param("mode") String mode);

    @Query("SELECT m FROM DirectMessage m WHERE " +
           "((m.sender.id = :userId AND (m.deletedBySender = false OR m.deletedBySender IS NULL)) OR " +
           "(m.receiver.id = :userId AND (m.deletedByReceiver = false OR m.deletedByReceiver IS NULL))) " +
           "AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = UPPER(:mode) ORDER BY m.createdAt DESC")
    List<DirectMessage> findAllUserMessagesByMode(@Param("userId") Long userId, @Param("mode") String mode);

    @Query("SELECT m FROM DirectMessage m WHERE " +
           "((m.sender.id = :user1 AND m.receiver.id = :user2) OR " +
           "(m.sender.id = :user2 AND m.receiver.id = :user1)) " +
           "AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = UPPER(:mode)")
    List<DirectMessage> findAllMessagesBetweenUsers(@Param("user1") Long user1, @Param("user2") Long user2, @Param("mode") String mode);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE DirectMessage m SET m.chatMode = 'DIRECT' WHERE ((m.sender.id = :user1 AND m.receiver.id = :user2) OR (m.sender.id = :user2 AND m.receiver.id = :user1)) AND UPPER(m.chatMode) = 'GHOST'")
    void revealIdentities(@Param("user1") Long user1, @Param("user2") Long user2);

    @Query("SELECT CASE WHEN COUNT(m) > 0 THEN true ELSE false END FROM DirectMessage m WHERE " +
           "(m.sender.id = :senderId AND m.receiver.id = :receiverId AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = 'DIRECT') OR " +
           "(((m.sender.id = :senderId AND m.receiver.id = :receiverId) OR (m.sender.id = :receiverId AND m.receiver.id = :senderId)) AND m.messageType = 'SYSTEM' AND m.content LIKE 'Identities Revealed%')")
    boolean hasUserRevealedTo(@Param("senderId") Long senderId, @Param("receiverId") Long receiverId);

    @Query("SELECT COUNT(m) FROM DirectMessage m WHERE m.receiver.id = :myId AND m.sender.id = :partnerId AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = UPPER(:mode) AND (m.isRead = false OR m.isRead IS NULL) AND (m.deletedByReceiver = false OR m.deletedByReceiver IS NULL)")
    long countUnreadMessagesFromPartner(@Param("myId") Long myId, @Param("partnerId") Long partnerId, @Param("mode") String mode);

    @Query("SELECT COUNT(m) FROM DirectMessage m WHERE m.receiver.id = :myId AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = UPPER(:mode) AND (m.isRead = false OR m.isRead IS NULL) AND (m.deletedByReceiver = false OR m.deletedByReceiver IS NULL)")
    long countTotalUnreadByMode(@Param("myId") Long myId, @Param("mode") String mode);

    @Query("SELECT COUNT(m) FROM DirectMessage m WHERE m.receiver.id = :myId AND (m.isRead = false OR m.isRead IS NULL) AND (m.deletedByReceiver = false OR m.deletedByReceiver IS NULL)")
    long countTotalUnread(@Param("myId") Long myId);

    @org.springframework.data.jpa.repository.Query("SELECT m FROM DirectMessage m WHERE m.content LIKE '[POLL]%' AND (m.content LIKE CONCAT('%\"pollId\":', :pollId, ',%') OR m.content LIKE CONCAT('%\"pollId\":', :pollId, '}%')) ORDER BY m.id DESC")
    List<DirectMessage> findPollDirectMessages(@Param("pollId") Long pollId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE DirectMessage m SET m.isRead = true WHERE m.receiver.id = :myId AND m.sender.id = :partnerId AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = UPPER(:mode) AND (m.isRead = false OR m.isRead IS NULL)")
    int markMessagesAsRead(@Param("myId") Long myId, @Param("partnerId") Long userId, @Param("mode") String mode);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE DirectMessage m SET m.isRead = true WHERE m.receiver.id = :myId AND m.sender.id = :partnerId AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = UPPER(:mode) AND (m.isRead = false OR m.isRead IS NULL) AND ((UPPER(:threadKey) = 'G2G' AND (m.threadKey IS NULL OR m.threadKey = '' OR UPPER(m.threadKey) = 'G2G')) OR (UPPER(:threadKey) = 'DIRECT' AND (m.threadKey IS NULL OR m.threadKey = '' OR UPPER(m.threadKey) = 'DIRECT')) OR UPPER(m.threadKey) = UPPER(:threadKey))")
    int markMessagesAsReadByThread(@Param("myId") Long myId, @Param("partnerId") Long userId, @Param("mode") String mode, @Param("threadKey") String threadKey);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE DirectMessage m SET m.chatMode = 'DIRECT', m.threadKey = 'DIRECT' WHERE ((m.sender.id = :user1 AND m.receiver.id = :user2) OR (m.sender.id = :user2 AND m.receiver.id = :user1)) AND UPPER(m.chatMode) = 'GHOST' AND ((UPPER(:threadKey) = 'G2G' AND (m.threadKey IS NULL OR m.threadKey = '' OR UPPER(m.threadKey) = 'G2G')) OR UPPER(m.threadKey) = UPPER(:threadKey))")
    void revealIdentitiesByThread(@Param("user1") Long user1, @Param("user2") Long user2, @Param("threadKey") String threadKey);

    @Query("SELECT m FROM DirectMessage m WHERE ((m.sender.id = :user1 AND m.receiver.id = :user2) OR (m.sender.id = :user2 AND m.receiver.id = :user1)) AND UPPER(COALESCE(m.chatMode, 'DIRECT')) = UPPER(:mode) AND ((UPPER(:threadKey) = 'G2G' AND (m.threadKey IS NULL OR m.threadKey = '' OR UPPER(m.threadKey) = 'G2G')) OR (UPPER(:threadKey) = 'DIRECT' AND (m.threadKey IS NULL OR m.threadKey = '' OR UPPER(m.threadKey) = 'DIRECT')) OR UPPER(m.threadKey) = UPPER(:threadKey))")
    List<DirectMessage> findAllMessagesBetweenUsersByThread(@Param("user1") Long user1, @Param("user2") Long user2, @Param("mode") String mode, @Param("threadKey") String threadKey);

    @Query("SELECT m FROM DirectMessage m LEFT JOIN FETCH m.sender LEFT JOIN FETCH m.receiver WHERE m.unlockAt IS NOT NULL AND m.unlockAt <= :now AND (m.capsuleUnlockedNotified = false OR m.capsuleUnlockedNotified IS NULL)")
    List<DirectMessage> findDueDmCapsules(@Param("now") java.time.Instant now);
}
