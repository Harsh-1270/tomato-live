package com.tomato.live.dispatch;

import com.tomato.live.common.AppProperties;
import com.tomato.live.common.DbClock;
import com.tomato.live.order.DispatchJob;
import com.tomato.live.order.DispatchJobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class DispatchJobClaimService {

    private final DispatchJobRepository dispatchJobRepository;
    private final DbClock dbClock;
    private final AppProperties properties;

    public DispatchJobClaimService(
            DispatchJobRepository dispatchJobRepository,
            DbClock dbClock,
            AppProperties properties
    ) {
        this.dispatchJobRepository = dispatchJobRepository;
        this.dbClock = dbClock;
        this.properties = properties;
    }

    /**
     * Claims a batch of due dispatch jobs in a short transaction using FOR UPDATE SKIP LOCKED
     * and stamps a crash-recovery lease (locked_until).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<String> claimBatch(String workerId, int limit) {
        List<String> ids = dispatchJobRepository.claimDueJobIds(limit);
        if (ids.isEmpty()) {
            return List.of();
        }
        Instant now = dbClock.now();
        Instant leaseUntil = now.plusSeconds(Math.max(5, properties.dispatch().leaseSeconds()));
        List<DispatchJob> jobs = dispatchJobRepository.findByIdIn(ids);
        for (DispatchJob job : jobs) {
            job.claim(workerId, leaseUntil, now);
        }
        dispatchJobRepository.saveAll(jobs);
        return ids;
    }
}
