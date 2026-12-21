package com.tomato.live.order;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface DispatchJobRepository extends JpaRepository<DispatchJob, String> {
    Optional<DispatchJob> findByOrderId(String orderId);
}
