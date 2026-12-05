package com.swiftdrop.order.config;

import com.swiftdrop.order.service.promise.DeliveryPromise;
import com.swiftdrop.order.service.promise.HttpClosedDaysClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;

/** The clock and the dispatch calendar the delivery promise reads. */
@Configuration
public class DispatchCalendarConfig {

    /**
     * Real Sri Lanka time, unless {@code swiftdrop.demo.clock-offset} (env {@code SWIFTDROP_DEMO_CLOCK_OFFSET},
     * e.g. {@code -PT11H30M}) moves it for a demo; keep it equal to dispatch-assignment-service's.
     */
    @Bean
    public Clock clock(@Value("${swiftdrop.demo.clock-offset:PT0S}") Duration demoOffset) {
        Clock real = Clock.system(DeliveryPromise.ZONE);
        if (demoOffset.isZero()) {
            return real;
        }
        LoggerFactory.getLogger(DispatchCalendarConfig.class)
                .warn("DEMO CLOCK: booking cut-offs run {} from the real time", demoOffset);
        return Clock.offset(real, demoOffset);
    }

    @Bean
    public HttpClosedDaysClient httpClosedDaysClient(RestClient.Builder builder,
                                                     @Value("${dispatch.service.url}") String baseUrl) {
        return new HttpClosedDaysClient(PricingClientConfig.buildRestClient(builder, baseUrl, 1000, 3000));
    }
}
