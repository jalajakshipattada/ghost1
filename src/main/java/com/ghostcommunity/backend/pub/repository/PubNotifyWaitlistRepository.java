package com.ghostcommunity.backend.pub.repository;

import com.ghostcommunity.backend.pub.model.PubNotifyWaitlist;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PubNotifyWaitlistRepository extends JpaRepository<PubNotifyWaitlist, Long> {
    boolean existsByCollegeIdAndUserId(Long collegeId, Long userId);
    Optional<PubNotifyWaitlist> findByCollegeIdAndUserId(Long collegeId, Long userId);
    List<PubNotifyWaitlist> findByCollegeId(Long collegeId);
}
