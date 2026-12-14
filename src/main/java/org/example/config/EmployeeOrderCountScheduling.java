package org.example.config;

import lombok.RequiredArgsConstructor;
import org.example.repository.EmployeeOrderCountRollup;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Profile("!test")
@RequiredArgsConstructor
class EmployeeOrderCountScheduling {
    private final EmployeeOrderCountRollup rollup;

    @Scheduled(fixedDelay = 250)
    void compact() {
        rollup.compact();
    }
}
