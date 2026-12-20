package com.ghostcommunity.backend.repository;

import com.ghostcommunity.backend.model.WeirdStoryPart;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Repository
public interface WeirdStoryPartRepository extends JpaRepository<WeirdStoryPart, Long> {

    @Query("SELECT p FROM WeirdStoryPart p LEFT JOIN FETCH p.author a LEFT JOIN FETCH a.primarySection WHERE p.story.id = :storyId ORDER BY p.partNumber ASC")
    List<WeirdStoryPart> findByStoryIdOrderByPartNumberAsc(@Param("storyId") Long storyId);

    boolean existsByStoryIdAndAuthorId(Long storyId, Long authorId);

    @Modifying
    @Transactional
    @Query("DELETE FROM WeirdStoryPart p WHERE p.story.id = :storyId")
    void deleteByStoryId(@Param("storyId") Long storyId);

    @Modifying
    @Transactional
    @Query("DELETE FROM WeirdStoryPart p WHERE p.story.id IN (SELECT s.id FROM WeirdStory s WHERE s.section.id = :sectionId)")
    void deleteBySectionId(@Param("sectionId") Long sectionId);

    @Modifying
    @Transactional
    @Query("DELETE FROM WeirdStoryPart p WHERE p.story.id IN (SELECT s.id FROM WeirdStory s WHERE s.college.id = :collegeId)")
    void deleteByCollegeId(@Param("collegeId") Long collegeId);
}
