package com.tomato.live.order;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") String id);

    List<Order> findByStatusAndAssignedRiderIdIsNull(OrderStatus status);

    @Query("SELECT o FROM Order o WHERE o.assignedRiderId = :riderId AND o.status IN :statuses")
    List<Order> findByAssignedRiderIdAndStatusIn(
            @Param("riderId") String riderId,
            @Param("statuses") Collection<OrderStatus> statuses
    );

    @Query("SELECT o FROM Order o WHERE o.assignedRiderId IN :riderIds AND o.status IN ('READY', 'PICKED_UP')")
    List<Order> findActiveByAssignedRiderIds(@Param("riderIds") Collection<String> riderIds);

    List<Order> findTop100ByOrderByCreatedAtDesc();

    List<Order> findByStatusIn(Collection<OrderStatus> statuses);

    List<Order> findByCustomerIdOrderByCreatedAtDesc(String customerId);

    List<Order> findByRestaurantIdOrderByCreatedAtDesc(String restaurantId);

    List<Order> findByAssignedRiderIdOrderByUpdatedAtDesc(String riderId);
}
