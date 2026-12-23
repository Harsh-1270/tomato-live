package com.tomato.live.tracking;

import com.tomato.live.common.security.JwtPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Tracking", description = "Real-time SSE tracking stream and dynamic ETA")
public class TrackingController {

    private final TrackingService trackingService;

    public TrackingController(TrackingService trackingService) {
        this.trackingService = trackingService;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Subscribe to live order tracking updates and ETA via SSE")
    public SseEmitter trackOrder(
            @PathVariable("id") String orderId,
            @AuthenticationPrincipal JwtPrincipal principal,
            HttpServletResponse response
    ) {
        // Prevent reverse proxies (Nginx/Caddy/Cloudflare) from buffering live SSE events
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        return trackingService.subscribeOrder(orderId, principal);
    }
}
