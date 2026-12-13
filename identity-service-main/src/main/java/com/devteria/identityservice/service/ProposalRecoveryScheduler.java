package com.devteria.identityservice.service;

import com.devteria.identityservice.repository.AdminActionProposalRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Tác vụ định kỳ tự động phục hồi các đề xuất quản trị bị kẹt ở trạng thái EXECUTING
 * khi máy chủ ứng dụng bị khởi động lại hoặc gặp sự cố bất ngờ trong quá trình upload I/O.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ProposalRecoveryScheduler {

    private final AdminActionProposalRepository proposalRepository;
    private final Clock clock;

    /**
     * Chạy định kỳ mỗi 2 phút (120,000 ms), quét các đề xuất bị kẹt ở EXECUTING quá 5 phút
     * tính từ executing_started_at và chuyển về trạng thái FAILED kèm gia hạn TTL để Admin có thể thử lại.
     */
    @Scheduled(fixedRate = 120000)
    @Transactional
    public void recoverStuckExecutingProposals() {
        LocalDateTime threshold = LocalDateTime.now(clock).minusMinutes(5);
        LocalDateTime extendedTtl = LocalDateTime.now(clock).plusMinutes(10);
        int recoveredCount = proposalRepository.markStuckProposalsFailed(
                threshold,
                extendedTtl,
                "Hệ thống bị gián đoạn hoặc quá tải trong quá trình thực thi. Vui lòng bấm Thử lại."
        );

        if (recoveredCount > 0) {
            log.warn("[AI Admin Scheduler] Đã tự động phục hồi {} đề xuất bị kẹt ở trạng thái EXECUTING quá 5 phút.", recoveredCount);
        }
    }
}
