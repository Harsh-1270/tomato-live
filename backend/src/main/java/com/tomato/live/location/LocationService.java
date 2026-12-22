package com.tomato.live.location;

import com.tomato.live.auth.RiderRepository;
import com.tomato.live.auth.Role;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import com.tomato.live.common.security.JwtPrincipal;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;

@Service
public class LocationService {

    private final LocationStore locationStore;
    private final RiderRepository riderRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public LocationService(
            LocationStore locationStore,
            RiderRepository riderRepository,
            ApplicationEventPublisher eventPublisher,
            Clock clock
    ) {
        this.locationStore = locationStore;
        this.riderRepository = riderRepository;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    /**
     * Hot path: writes ONLY to Redis (0 MySQL writes per 5-second ping!).
     */
    public LocationDtos.PingResponse recordPing(String riderId, LocationDtos.PingRequest req, JwtPrincipal principal) {
        if (principal.role() != Role.ADMIN && (principal.role() != Role.RIDER || !riderId.equals(principal.actorId()))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only the rider or admin can publish location updates");
        }
        if (!riderRepository.existsById(riderId)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Rider not found: " + riderId);
        }

        // Always stamp freshness with server UTC clock so skewed client clocks cannot bypass 60s offline eviction
        Instant now = Instant.now(clock);
        locationStore.recordPing(riderId, req.lat(), req.lng(), req.heading(), req.speedMps(), now.toEpochMilli());

        Set<String> activeOrders = locationStore.getActiveOrders(riderId);
        eventPublisher.publishEvent(new RiderLocationUpdatedEvent(
                riderId, req.lat(), req.lng(), req.heading(), req.speedMps(), now, activeOrders
        ));

        return new LocationDtos.PingResponse(riderId, req.lat(), req.lng(), true, now, activeOrders);
    }
}
