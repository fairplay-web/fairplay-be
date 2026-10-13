package com.fairplay.ai.client;

import java.time.Duration;

public interface ReviewClient {
    String review(ReviewInput input, Duration timeout);
}
