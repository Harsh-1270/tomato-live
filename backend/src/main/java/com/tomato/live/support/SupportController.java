package com.tomato.live.support;

import com.tomato.live.common.security.JwtPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
@Tag(name = "AI Support", description = "Grounded tool-calling support assistant and delay classification")
public class SupportController {

    public record SupportAskPayload(
            @NotBlank @Size(max = 64) String orderId,
            @NotBlank @Size(max = 500) String question
    ) {}

    private final AiSupportService aiSupportService;

    public SupportController(AiSupportService aiSupportService) {
        this.aiSupportService = aiSupportService;
    }

    @PostMapping("/ask")
    @Operation(summary = "Ask grounded questions about an order via read-only tool calls")
    public ResponseEntity<AiSupportService.AskResponse> ask(
            @Valid @RequestBody SupportAskPayload request,
            @AuthenticationPrincipal JwtPrincipal principal
    ) {
        return ResponseEntity.ok(aiSupportService.ask(
                new AiSupportService.AskRequest(request.orderId(), request.question()),
                principal
        ));
    }
}
