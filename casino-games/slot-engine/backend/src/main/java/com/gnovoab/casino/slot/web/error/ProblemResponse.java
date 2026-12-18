package com.gnovoab.casino.slot.web.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.shared.FieldError;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** RFC 7807/9457 ProblemDetail JSON body matching the openapi contract. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProblemResponse(
    String type,
    String title,
    int status,
    String detail,
    String errorCode,
    @Nullable List<FieldError> fieldErrors,
    @Nullable UUID roundId,
    @Nullable RoundStatus roundStatus) {}
