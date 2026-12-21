package com.tomato.live.common.error;

import java.time.Instant;
import java.util.List;

public record ApiErrorResponse(ErrorBody error) {

    public record ErrorBody(
            String code,
            String message,
            int status,
            Instant timestamp,
            String path,
            String traceId,
            List<FieldErrorDetail> details
    ) {}

    public record FieldErrorDetail(String field, String message) {}

    public static ApiErrorResponse of(
            ErrorCode code,
            String message,
            String path,
            String traceId,
            List<FieldErrorDetail> details
    ) {
        return new ApiErrorResponse(new ErrorBody(
                code.name(),
                message,
                code.getStatus().value(),
                Instant.now(),
                path,
                traceId,
                details == null ? List.of() : details
        ));
    }
}
