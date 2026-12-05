package com.swiftdrop.dispatch.config;

import com.swiftdrop.dispatch.service.WorkingDay;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;
import java.time.Duration;

/**
 * The clock the working-day rules read, in Sri Lanka time; tests replace it with a fixed one.
 *
 * <p>{@code swiftdrop.demo.clock-offset} (env {@code SWIFTDROP_DEMO_CLOCK_OFFSET}, an ISO-8601 duration such as
 * {@code -PT11H30M}) moves this clock for a demo outside working hours. Zero, the default, is the real time.
 * Set the same offset on customer-order-service, and turn the night shift clean-up off for the demo.</p>
 */
@Configuration
@EnableScheduling
public class ClockConfig {

    private static final Logger log = LoggerFactory.getLogger(ClockConfig.class);

    @Bean
    public Clock clock(@Value("${swiftdrop.demo.clock-offset:PT0S}") Duration demoOffset) {
        Clock real = Clock.system(WorkingDay.ZONE);
        if (demoOffset.isZero()) {
            return real;
        }
        log.warn("DEMO CLOCK: working-day rules run {} from the real time", demoOffset);
        return Clock.offset(real, demoOffset);
    }
}
