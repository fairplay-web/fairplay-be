package com.fairplay.ai.client;

import com.fairplay.ai.dto.AiEvaluationResponse.FailureCode;

public class EvaluationFailure extends RuntimeException {
    private final FailureCode code;
    public EvaluationFailure(FailureCode code) {
        super(code.name());
        this.code = code;
    }
    public FailureCode code() { return code; }
    public boolean retryable() {
        return code == FailureCode.UPSTREAM_UNAVAILABLE || code == FailureCode.OUTPUT_VALIDATION_FAILED;
    }
}
