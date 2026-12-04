package com.swiftdrop.notification.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ReservedEmailDomainsTest {

    @ParameterizedTest
    @ValueSource(strings = {"demo@example.com", "Demo@EXAMPLE.COM", "a@shop.example.org", "a@example.net.",
            "user-1@swiftdrop.example", "a@mail.test", "a@x.invalid", "a@localhost"})
    @DisplayName("Reserved test domains cannot receive mail")
    void reserved(String address) {
        assertThat(ReservedEmailDomains.isReserved(address)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"someone@gmail.com", "a@example.co", "a@myexample.com", "a@example.com.lk",
            "a@testing.lk", "no-at-sign", "trailing@", ""})
    @DisplayName("Real domains (and malformed input) are not treated as reserved")
    void notReserved(String address) {
        assertThat(ReservedEmailDomains.isReserved(address)).isFalse();
    }
}
