package com.ghostcommunity.backend.pub.repository;

import com.ghostcommunity.backend.pub.model.PubAvatarProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface PubAvatarProfileRepository extends JpaRepository<PubAvatarProfile, Long> {
}
