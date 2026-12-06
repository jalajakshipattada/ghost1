package com.ghostcommunity.backend.repository;

import com.ghostcommunity.backend.model.User;
import com.ghostcommunity.backend.model.UserStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);
    Optional<User> findByEmailIgnoreCase(String email);
    Optional<User> findByResetToken(String resetToken);
    boolean existsByEmail(String email);
    boolean existsByGhostNameAndCollegeId(String ghostName, Long collegeId);
    Optional<User> findByGhostNameAndCollegeId(String ghostName, Long collegeId);
    Optional<User> findFirstByGhostName(String ghostName);
    
    List<User> findByPrimarySectionIdAndStatus(Long sectionId, UserStatus status);
    List<User> findByCollegeIdAndStatus(Long collegeId, UserStatus status);
    List<User> findByPrimarySectionId(Long sectionId);
    List<User> findByCollegeId(Long collegeId);

    long countByPrimarySectionIdAndStatus(Long sectionId, UserStatus status);
    long countByPrimarySectionId(Long sectionId);
    long countByCollegeId(Long collegeId);
    long countByStatus(UserStatus status);

    @Query("SELECT u FROM User u JOIN FETCH u.primarySection JOIN FETCH u.college WHERE u.id = :id")
    Optional<User> findByIdWithSectionAndCollege(@Param("id") Long id);

    @Query("SELECT u FROM User u WHERE u.college.id = :collegeId AND " +
           "(LOWER(COALESCE(u.realName, '')) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(COALESCE(u.ghostName, '')) LIKE LOWER(CONCAT('%', :query, '%')))")
    List<User> searchCollegeUsers(@Param("collegeId") Long collegeId, @Param("query") String query);

    @Query("SELECT u FROM User u WHERE " +
           "LOWER(COALESCE(u.realName, '')) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(COALESCE(u.ghostName, '')) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(COALESCE(u.email, '')) LIKE LOWER(CONCAT('%', :query, '%'))")
    List<User> searchUsers(@Param("query") String query);

    @Query("SELECT u FROM User u LEFT JOIN FETCH u.college LEFT JOIN FETCH u.primarySection WHERE " +
           "(LOWER(COALESCE(u.realName, '')) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(COALESCE(u.ghostName, '')) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(COALESCE(u.college.name, '')) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(COALESCE(u.primarySection.name, '')) LIKE LOWER(CONCAT('%', :query, '%'))) AND " +
           "(u.status IS NULL OR (u.status != com.ghostcommunity.backend.model.UserStatus.SUSPENDED AND u.status != com.ghostcommunity.backend.model.UserStatus.BANNED)) " +
           "ORDER BY CASE " +
           "WHEN LOWER(COALESCE(u.realName, '')) = LOWER(:query) THEN 0 " +
           "WHEN LOWER(COALESCE(u.ghostName, '')) = LOWER(:query) THEN 1 " +
           "WHEN LOWER(COALESCE(u.realName, '')) LIKE LOWER(CONCAT(:query, '%')) THEN 2 " +
           "WHEN LOWER(COALESCE(u.ghostName, '')) LIKE LOWER(CONCAT(:query, '%')) THEN 3 " +
           "ELSE 4 END, u.realName ASC")
    List<User> searchAllByRealName(@Param("query") String query);

    @Query("SELECT u FROM User u WHERE u.college.id = :collegeId AND u.id <> :excludeUserId AND " +
           "(u.status IS NULL OR (u.status != com.ghostcommunity.backend.model.UserStatus.SUSPENDED AND u.status != com.ghostcommunity.backend.model.UserStatus.BANNED))")
    List<User> findActiveCollegeRecipients(@Param("collegeId") Long collegeId, @Param("excludeUserId") Long excludeUserId);

    @Query("SELECT u FROM User u WHERE u.college.id = :collegeId AND " +
           "(u.status IS NULL OR (u.status != com.ghostcommunity.backend.model.UserStatus.SUSPENDED AND u.status != com.ghostcommunity.backend.model.UserStatus.BANNED))")
    List<User> findAllActiveInCollege(@Param("collegeId") Long collegeId);

    @Query("SELECT u FROM User u WHERE u.primarySection.id = :sectionId AND u.id <> :excludeUserId AND " +
           "(u.status IS NULL OR (u.status != com.ghostcommunity.backend.model.UserStatus.SUSPENDED AND u.status != com.ghostcommunity.backend.model.UserStatus.BANNED))")
    List<User> findActiveSectionRecipients(@Param("sectionId") Long sectionId, @Param("excludeUserId") Long excludeUserId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE User u SET u.fcmToken = null WHERE u.fcmToken = :token AND u.id <> :userId")
    int clearTokenFromOtherUsers(@Param("token") String token, @Param("userId") Long userId);
}
