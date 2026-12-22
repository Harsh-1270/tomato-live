package com.tomato.live.dispatch;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collection;

@RestController
@RequestMapping("/api/ops")
@Tag(name = "Ops", description = "Operations, surge heatmap, and monitoring endpoints")
public class SurgeController {

    public record SurgeResponse(
            Collection<SurgeService.SurgeCell> cells,
            int totalWaitingOrders,
            int totalAvailableRiders
    ) {}

    private final SurgeService surgeService;

    public SurgeController(SurgeService surgeService) {
        this.surgeService = surgeService;
    }

    @GetMapping("/surge")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Get live surge multipliers by Geohash-5 city cell")
    public ResponseEntity<SurgeResponse> getSurge() {
        SurgeService.SurgeSnapshot snapshot = surgeService.computeSnapshot();
        return ResponseEntity.ok(new SurgeResponse(
                snapshot.cells().values(),
                snapshot.totalWaitingOrders(),
                snapshot.totalAvailableRiders()
        ));
    }
}
