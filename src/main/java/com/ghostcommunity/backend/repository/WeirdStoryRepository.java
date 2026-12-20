package com.ghostcommunity.backend.repository;

import com.ghostcommunity.backend.model.WeirdStory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
public interface WeirdStoryRepository extends JpaRepository<WeirdStory, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM WeirdStory s LEFT JOIN FETCH s.starter LEFT JOIN FETCH s.section LEFT JOIN FETCH s.college WHERE s.id = :id")
    Optional<WeirdStory> findByIdForUpdate(@Param("id") Long id);

    Optional<WeirdStory> findByMessageId(Long messageId);

    @Modifying
    @Transactional
    @Query("DELETE FROM WeirdStory s WHERE s.section.id = :sectionId")
    void deleteBySectionId(@Param("sectionId") Long sectionId);

    @Modifying
    @Transactional
    @Query("DELETE FROM WeirdStory s WHERE s.college.id = :collegeId")
    void deleteByCollegeId(@Param("collegeId") Long collegeId);
}
