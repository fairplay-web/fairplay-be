package com.fairplay.ai.client;

import com.fairplay.ai.dto.AiReviewResponse.FailureCode;
import lombok.Getter;

@Getter
public class ReviewFailure extends RuntimeException {
    private final FailureCode code;
    private final Long deliverableId;
    public ReviewFailure(FailureCode code) { this(code, null); }
    public ReviewFailure(FailureCode code, Long deliverableId) {
        this(code, deliverableId, null);
    }
    public ReviewFailure(FailureCode code, Long deliverableId, Throwable cause) {
        super(code.name(), cause);
        this.code = code;
        this.deliverableId = deliverableId;
    }
}
