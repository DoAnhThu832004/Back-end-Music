package com.devteria.identityservice.repository;

import com.devteria.identityservice.entity.AdminAuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface AdminAuditLogRepository extends JpaRepository<AdminAuditLog, String> {

    List<AdminAuditLog> findAllByAdminUsernameOrderByTimestampDesc(String adminUsername);

    Page<AdminAuditLog> findAllByTargetEntityIdOrderByTimestampDesc(String targetEntityId, Pageable pageable);

    Page<AdminAuditLog> findAllByActionTypeOrderByTimestampDesc(String actionType, Pageable pageable);
}
