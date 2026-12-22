package com.tomato.live.dispatch;

import com.tomato.live.common.security.JwtPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Offers", description = "Rider dispatch offers and atomic acceptance")
public class OfferController {

    private final DispatchService dispatchService;

    public OfferController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @GetMapping("/{id}/offers")
    @Operation(summary = "List active unexpired offers for a rider")
    public ResponseEntity<DispatchDtos.RiderOffersResponse> listOffers(
            @PathVariable("id") String riderId,
            @AuthenticationPrincipal JwtPrincipal principal
    ) {
        return ResponseEntity.ok(dispatchService.getActiveOffersForRider(riderId, principal));
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @Operation(summary = "Atomically accept a dispatch offer (enforces 30s DB clock expiry & capacity)")
    public ResponseEntity<DispatchDtos.AcceptOfferResponse> acceptOffer(
            @PathVariable("id") String riderId,
            @PathVariable("offerId") String offerId,
            @AuthenticationPrincipal JwtPrincipal principal
    ) {
        return ResponseEntity.ok(dispatchService.acceptOffer(riderId, offerId, principal));
    }

    @PostMapping("/{id}/offers/{offerId}/reject")
    @Operation(summary = "Explicitly decline an active offer so dispatch moves immediately to the next rider")
    public ResponseEntity<DispatchDtos.RejectOfferResponse> rejectOffer(
            @PathVariable("id") String riderId,
            @PathVariable("offerId") String offerId,
            @AuthenticationPrincipal JwtPrincipal principal
    ) {
        return ResponseEntity.ok(dispatchService.rejectOffer(riderId, offerId, principal));
    }
}
