package com.swiftdrop.dispatch.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class ClockConfigTest {

    @Test
    @DisplayName("Without a demo offset the clock is real Sri Lanka time")
    void realByDefault() {
        Clock clock = new ClockConfig().clock(Duration.ZERO);
        assertThat(clock.getZone()).isEqualTo(ZoneId.of("Asia/Colombo"));
        assertThat(Duration.between(clock.instant(), Instant.now()).abs()).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("A demo offset moves the working-day clock, e.g. a 20:15 demo runs at 08:45")
    void demoOffset() {
        Clock clock = new ClockConfig().clock(Duration.parse("-PT11H30M"));
        Duration behind = Duration.between(clock.instant(), Instant.now());
        assertThat(behind).isBetween(Duration.ofMinutes(690).minusSeconds(5), Duration.ofMinutes(690).plusSeconds(5));
        assertThat(clock.getZone()).isEqualTo(ZoneId.of("Asia/Colombo"));
    }
}
