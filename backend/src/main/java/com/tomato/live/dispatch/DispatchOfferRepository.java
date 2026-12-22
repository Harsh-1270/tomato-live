package com.tomato.live.dispatch;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DispatchOfferRepository extends JpaRepository<DispatchOffer, String> {

    record OfferPreview(String orderId, String riderId) {}

    /**
     * Scalar projection avoids caching a stale DispatchOffer entity in Hibernate's L1
     * persistence context before acquiring pessimistic locks in global DAG order.
     */
    @Query("SELECT new com.tomato.live.dispatch.DispatchOfferRepository$OfferPreview(o.orderId, o.riderId) FROM DispatchOffer o WHERE o.id = :id")
    Optional<OfferPreview> findPreviewById(@Param("id") String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM DispatchOffer o WHERE o.id = :id")
    Optional<DispatchOffer> findByIdForUpdate(@Param("id") String id);

    @Query("""
            SELECT o FROM DispatchOffer o
            WHERE o.riderId = :riderId
              AND o.status = 'PENDING'
              AND o.expiresAt > :now
            ORDER BY o.expiresAt ASC
            """)
    List<DispatchOffer> findActivePendingByRider(@Param("riderId") String riderId, @Param("now") Instant now);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM DispatchOffer o WHERE o.orderId = :orderId AND o.status = 'PENDING'")
    List<DispatchOffer> findPendingByOrderIdForUpdate(@Param("orderId") String orderId);

    @Query("SELECT DISTINCT o.riderId FROM DispatchOffer o WHERE o.orderId = :orderId")
    List<String> findOfferedRiderIdsByOrderId(@Param("orderId") String orderId);

    @Query("""
            SELECT o.riderId, COUNT(o)
            FROM DispatchOffer o
            WHERE o.riderId IN :riderIds
              AND o.status = 'PENDING'
              AND o.expiresAt > :now
            GROUP BY o.riderId
            """)
    List<Object[]> countActivePendingByRiderIds(@Param("riderIds") Collection<String> riderIds, @Param("now") Instant now);

    @Query("""
            SELECT COUNT(o) FROM DispatchOffer o
            WHERE o.riderId = :riderId
              AND o.status = 'PENDING'
              AND o.expiresAt > :now
            """)
    long countActivePendingForRider(@Param("riderId") String riderId, @Param("now") Instant now);

    long countByOrderIdAndStatus(String orderId, DispatchOfferStatus status);

    List<DispatchOffer> findByOrderIdOrderByCreatedAtDesc(String orderId);
}
