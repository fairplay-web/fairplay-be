package com.fairplay.ai.client;

public interface EvaluationClient {
    String evaluate(EvaluationInput input, String model, String promptVersion, String rubricVersion);
}
