package edu.campus.lab;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class LabApplication {
    public static void main(String[] args) {
        SpringApplication.run(LabApplication.class, args);
    }

    @Bean
    Clock labClock(@Value("${lab.fixed-now}") String fixedNow) {
        return fixedNow.isBlank()
                ? Clock.systemUTC()
                : Clock.fixed(Instant.parse(fixedNow), ZoneOffset.UTC);
    }
}
