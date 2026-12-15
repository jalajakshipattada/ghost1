package com.ghostcommunity.backend.repository;

import com.ghostcommunity.backend.model.SectionRead;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface SectionReadRepository extends JpaRepository<SectionRead, Long> {
    Optional<SectionRead> findByUserIdAndSectionId(Long userId, Long sectionId);

    @Query("SELECT MAX(sr.lastReadMessageId) FROM SectionRead sr WHERE sr.section.id = :sectionId AND sr.user.id <> :userId")
    Long findMaxLastReadMessageIdByOthers(@Param("sectionId") Long sectionId, @Param("userId") Long userId);

    @Query("SELECT sr FROM SectionRead sr JOIN FETCH sr.user u LEFT JOIN FETCH u.primarySection WHERE sr.section.id = :sectionId AND sr.user.id <> :senderId AND sr.lastReadMessageId >= :messageId ORDER BY sr.updatedAt DESC")
    List<SectionRead> findViewersForMessage(@Param("sectionId") Long sectionId, @Param("senderId") Long senderId, @Param("messageId") Long messageId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("DELETE FROM SectionRead sr WHERE sr.section.id = :sectionId")
    void deleteBySectionId(@Param("sectionId") Long sectionId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("DELETE FROM SectionRead sr WHERE sr.section.college.id = :collegeId")
    void deleteByCollegeId(@Param("collegeId") Long collegeId);
}
