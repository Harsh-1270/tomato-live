package com.tomato.live.dispatch;

import com.tomato.live.common.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asynchronous dispatch worker driven by the durable dispatch_jobs outbox table.
 * Never executes dispatch inside HTTP request threads.
 * Combines:
 *  - Fast wake-up doorbell afterOrderReady commits (<100ms dispatch latency)
 *  - Reliable scheduled SKIP LOCKED polling for 30s offer expiry & crash recovery
 */
@Component
@ConditionalOnProperty(prefix = "app.dispatch", name = "worker-enabled", havingValue = "true", matchIfMissing = true)
public class DispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private final DispatchJobClaimService claimService;
    private final DispatchService dispatchService;
    private final AppProperties properties;
    private final ExecutorService executor = Executors.newFixedThreadPool(4);

    public DispatchWorker(
            DispatchJobClaimService claimService,
            DispatchService dispatchService,
            AppProperties properties
    ) {
        this.claimService = claimService;
        this.dispatchService = dispatchService;
        this.properties = properties;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrderReady(OrderReadyEvent event) {
        executor.submit(() -> {
            try {
                dispatchService.processJobByOrderId(event.orderId());
            } catch (Exception ex) {
                log.warn("Doorbell dispatch failed for order {}, poll loop will retry: {}", event.orderId(), ex.getMessage());
            }
        });
    }

    @Scheduled(fixedDelayString = "${app.dispatch.poll-interval-ms:500}")
    public void pollAndDispatch() {
        try {
            List<String> jobIds = claimService.claimBatch(workerId, properties.dispatch().batchSize());
            for (String jobId : jobIds) {
                try {
                    dispatchService.processJob(jobId);
                } catch (Exception ex) {
                    log.warn("Dispatch job {} failed: {}", jobId, ex.getMessage());
                }
            }
        } catch (Exception ex) {
            log.warn("Dispatch poll cycle error: {}", ex.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
