package com.tomato.live.location;

import com.tomato.live.common.security.JwtPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Locations", description = "High-frequency rider GPS ingestion (Redis GEO)")
public class LocationController {

    private final LocationService locationService;

    public LocationController(LocationService locationService) {
        this.locationService = locationService;
    }

    @PostMapping("/{id}/location")
    @Operation(summary = "Submit a rider GPS ping (writes to Redis only; offline after 60s silence)")
    public ResponseEntity<LocationDtos.PingResponse> ping(
            @PathVariable("id") String riderId,
            @Valid @RequestBody LocationDtos.PingRequest request,
            @AuthenticationPrincipal JwtPrincipal principal
    ) {
        return ResponseEntity.ok(locationService.recordPing(riderId, request, principal));
    }
}
