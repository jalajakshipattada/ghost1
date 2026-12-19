package com.ghostcommunity.backend.repository;

import com.ghostcommunity.backend.model.PostLike;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.List;

@Repository
public interface PostLikeRepository extends JpaRepository<PostLike, Long> {
    int countByPostId(Long postId);
    Optional<PostLike> findByPostIdAndUserId(Long postId, Long userId);
    boolean existsByPostIdAndUserId(Long postId, Long userId);

    @Query("SELECT COALESCE(SUM(COALESCE(pl.voteValue, 1)), 0) FROM PostLike pl WHERE pl.post.id = :postId")
    int getScoreByPostId(@Param("postId") Long postId);

    @Query("SELECT pl.post.id, COALESCE(SUM(COALESCE(pl.voteValue, 1)), 0) FROM PostLike pl WHERE pl.post.id IN :postIds GROUP BY pl.post.id")
    List<Object[]> getScoresByPostIds(@Param("postIds") List<Long> postIds);

    @Query("SELECT pl.post.id, COALESCE(pl.voteValue, 1) FROM PostLike pl WHERE pl.user.id = :userId AND pl.post.id IN :postIds")
    List<Object[]> findUserVotesByPostIds(@Param("userId") Long userId, @Param("postIds") List<Long> postIds);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Query("DELETE FROM PostLike pl WHERE pl.post.id = :postId")
    void deleteByPostId(@org.springframework.data.repository.query.Param("postId") Long postId);
}
