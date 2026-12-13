package com.devteria.identityservice.repository;

import com.devteria.identityservice.entity.ChatSession;
import com.devteria.identityservice.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface ChatSessionRepository extends JpaRepository<ChatSession, String> {
    List<ChatSession> findByUserOrderByUpdatedAtDesc(User user);
    Optional<ChatSession> findFirstByUserOrderByUpdatedAtDesc(User user);
    boolean existsByIdAndUser(String id, User user);

    /*
     * Khóa stream có hạn (lease) cho phiên chat. Dùng native SQL vì cột stream_lease_until được map
     * insertable/updatable = false: entity không bao giờ ghi đè cột này khi lưu session (đổi tiêu đề...).
     * Một câu UPDATE có điều kiện là nguyên tử ở DB, nên đúng cả khi chạy nhiều instance.
     */
    @Modifying
    @Transactional
    @Query(value = "UPDATE chat_session SET stream_lease_until = :until "
            + "WHERE id = :id AND (stream_lease_until IS NULL OR stream_lease_until < :now)", nativeQuery = true)
    int tryAcquireStreamLease(@Param("id") String id, @Param("now") LocalDateTime now, @Param("until") LocalDateTime until);

    @Modifying
    @Transactional
    @Query(value = "UPDATE chat_session SET stream_lease_until = NULL WHERE id = :id", nativeQuery = true)
    int releaseStreamLease(@Param("id") String id);

    @Query(value = "SELECT COUNT(*) FROM chat_session WHERE id = :id AND stream_lease_until >= :now", nativeQuery = true)
    long countActiveStreamLease(@Param("id") String id, @Param("now") LocalDateTime now);
}
