package com.tomato.live.order;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface DispatchJobRepository extends JpaRepository<DispatchJob, String> {

    Optional<DispatchJob> findByOrderId(String orderId);

    /**
     * MySQL 8+ FOR UPDATE SKIP LOCKED claim query: allows N parallel dispatch workers
     * to claim disjoint batches without blocking or double-picking the same job.
     */
    @Query(value = """
            SELECT id FROM dispatch_jobs
            WHERE status IN ('PENDING', 'WAITING_OFFER')
              AND next_attempt_at <= CURRENT_TIMESTAMP(6)
              AND (locked_until IS NULL OR locked_until < CURRENT_TIMESTAMP(6))
            ORDER BY priority DESC, next_attempt_at ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<String> claimDueJobIds(@Param("limit") int limit);

    List<DispatchJob> findByIdIn(List<String> ids);
}
