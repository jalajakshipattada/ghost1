package com.ghostcommunity.backend.repository;

import com.ghostcommunity.backend.model.CollegeRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface CollegeRequestRepository extends JpaRepository<CollegeRequest, Long> {
    List<CollegeRequest> findAllByOrderByCreatedAtDesc();
}
