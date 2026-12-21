package com.tomato.live.order;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, String> {
    Optional<IdempotencyKey> findByActorIdAndIdempotencyKey(String actorId, String idempotencyKey);
}
