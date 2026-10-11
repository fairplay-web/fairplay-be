package com.fairplay.common.config;

import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fairplay.common.json.UtcOffsetDateTimeDeserializer;
import com.fairplay.common.json.UtcOffsetDateTimeSerializer;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ApiTimeConfig {
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public SimpleModule apiTimeModule() {
        SimpleModule timeModule = new SimpleModule("api-utc-time");
        timeModule.addSerializer(OffsetDateTime.class, new UtcOffsetDateTimeSerializer());
        timeModule.addDeserializer(OffsetDateTime.class, new UtcOffsetDateTimeDeserializer());
        return timeModule;
    }
}
