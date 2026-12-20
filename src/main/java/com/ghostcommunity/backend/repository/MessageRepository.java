package com.ghostcommunity.backend.repository;

import com.ghostcommunity.backend.model.Message;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MessageRepository extends JpaRepository<Message, Long> {
    // Get messages for a specific section
    List<Message> findByDestinationSectionIdOrderByCreatedAtAsc(Long sectionId);
    
    // Get messages for the "All College" feed (where section is null)
    List<Message> findByCollegeIdAndDestinationSectionIsNullOrderByCreatedAtAsc(Long collegeId);

    // Get total message count for a section (used for unread counts)
    long countByDestinationSectionId(Long sectionId);

    @org.springframework.data.jpa.repository.Query("SELECT MAX(m.id) FROM Message m WHERE m.destinationSection.id = :sectionId")
    Long findMaxIdByDestinationSectionId(@org.springframework.data.repository.query.Param("sectionId") Long sectionId);

    @org.springframework.data.jpa.repository.Query("SELECT COUNT(m) FROM Message m WHERE m.destinationSection.id = :sectionId AND (m.author IS NULL OR m.author.id != :userId) AND (:lastReadMessageId IS NULL OR m.id > :lastReadMessageId)")
    long countUnreadMessages(@org.springframework.data.repository.query.Param("sectionId") Long sectionId, @org.springframework.data.repository.query.Param("userId") Long userId, @org.springframework.data.repository.query.Param("lastReadMessageId") Long lastReadMessageId);

    @org.springframework.data.jpa.repository.Query("SELECT COUNT(m) FROM Message m WHERE m.destinationSection.id = :sectionId AND (m.author IS NULL OR m.author.id != :userId) AND m.createdAt >= :afterTime")
    long countUnreadSince(@org.springframework.data.repository.query.Param("sectionId") Long sectionId, @org.springframework.data.repository.query.Param("userId") Long userId, @org.springframework.data.repository.query.Param("afterTime") java.time.LocalDateTime afterTime);

    @org.springframework.data.jpa.repository.Query("SELECT m FROM Message m WHERE m.content LIKE '[POLL]%' AND (m.content LIKE CONCAT('%\"pollId\":', :pollId, ',%') OR m.content LIKE CONCAT('%\"pollId\":', :pollId, '}%')) ORDER BY m.id DESC")
    List<Message> findPollMessages(@org.springframework.data.repository.query.Param("pollId") Long pollId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Query("DELETE FROM Message m WHERE m.destinationSection.id = :sectionId")
    void deleteByDestinationSectionId(@org.springframework.data.repository.query.Param("sectionId") Long sectionId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Query("DELETE FROM Message m WHERE m.college.id = :collegeId")
    void deleteByCollegeId(@org.springframework.data.repository.query.Param("collegeId") Long collegeId);

    @org.springframework.data.jpa.repository.Query("SELECT m FROM Message m LEFT JOIN FETCH m.author LEFT JOIN FETCH m.destinationSection LEFT JOIN FETCH m.college WHERE m.unlockAt IS NOT NULL AND m.unlockAt <= :now AND (m.capsuleUnlockedNotified = false OR m.capsuleUnlockedNotified IS NULL)")
    List<Message> findDueCapsules(@org.springframework.data.repository.query.Param("now") java.time.Instant now);
}
