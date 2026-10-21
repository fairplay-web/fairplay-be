package com.fairplay.common.config;

import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fairplay.common.json.KstLocalDateTimeDeserializer;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ApiTimeConfig {
    @Bean
    public Clock clock() {
        return Clock.system(ZoneId.of("Asia/Seoul"));
    }

    @Bean
    public SimpleModule apiTimeModule() {
        SimpleModule timeModule = new SimpleModule("api-kst-time");
        timeModule.addDeserializer(LocalDateTime.class, new KstLocalDateTimeDeserializer());
        return timeModule;
    }
}
