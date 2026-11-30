package com.swiftdrop.webhook.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@code WEBHOOK_SECRET_KEYRING} validation: every unusable configuration stops the service, without leaking keys. */
class SecretKeyringTest {

    private final String key1 = TestKeyrings.randomKey();
    private final String key2 = TestKeyrings.randomKey();

    private static Map<String, String> keys(String... idThenKey) {
        Map<String, String> keys = new LinkedHashMap<>();
        for (int i = 0; i < idThenKey.length; i += 2) {
            keys.put(idThenKey[i], idThenKey[i + 1]);
        }
        return keys;
    }

    /** Asserts the keyring is refused and that the message gives away no key material. */
    private void refused(String raw, String messagePart) {
        assertThatThrownBy(() -> SecretKeyring.parse(raw))
                .isInstanceOf(SecretKeyring.InvalidKeyringException.class)
                .hasMessageContaining(messagePart)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(key1).doesNotContain(key2)
                        .doesNotContain(key1.substring(0, 10)));
    }

    @Test
    @DisplayName("a single-key keyring is accepted; the active key is the one listed")
    void singleKey() {
        SecretKeyring ring = SecretKeyring.parse(TestKeyrings.json("v1", keys("v1", key1)));
        assertThat(ring.activeKeyId()).isEqualTo("v1");
        assertThat(ring.keyIds()).containsExactly("v1");
        assertThat(ring.key("v1").getEncoded()).isEqualTo(Base64.getDecoder().decode(key1));
        assertThat(ring.toString()).doesNotContain(key1);
    }

    @Test
    @DisplayName("several keys are accepted, the active one can be any of them, and surrounding whitespace is fine")
    void multipleKeys() {
        SecretKeyring ring = SecretKeyring.parse("  " + TestKeyrings.json("v2", keys("v1", key1, "v2", key2)) + "\n");
        assertThat(ring.activeKeyId()).isEqualTo("v2");
        assertThat(ring.keyIds()).containsExactly("v1", "v2");
        assertThat(ring.contains("v1")).isTrue();
        assertThat(ring.contains("v3")).isFalse();
        assertThat(ring.contains(null)).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\n"})
    @DisplayName("a missing keyring stops the service")
    void missing(String raw) {
        refused(raw, "WEBHOOK_SECRET_KEYRING is not set");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "not json", "{\"activeKeyId\":\"v1\",}", "{\"activeKeyId\":\"v1\"} trailing"})
    @DisplayName("malformed JSON stops the service")
    void malformed(String raw) {
        refused(raw, "not valid JSON");
    }

    @Test
    @DisplayName("JSON that is not an object, has unknown fields, or repeats a key id is refused")
    void wrongShape() {
        refused("[]", "must be a JSON object");
        refused("\"v1\"", "must be a JSON object");
        refused("{\"activeKeyId\":\"v1\",\"keys\":{\"v1\":\"" + key1 + "\"},\"previous\":\"x\"}", "unknown field");
        refused("{\"activeKeyId\":\"v1\",\"keys\":{\"v1\":\"" + key1 + "\",\"v1\":\"" + key2 + "\"}}", "not valid JSON");
    }

    @Test
    @DisplayName("a missing or empty activeKeyId, or one that is not a key, is refused")
    void activeKeyId() {
        refused("{\"keys\":{\"v1\":\"" + key1 + "\"}}", "needs an activeKeyId");
        refused("{\"activeKeyId\":\"\",\"keys\":{\"v1\":\"" + key1 + "\"}}", "needs an activeKeyId");
        refused("{\"activeKeyId\":1,\"keys\":{\"v1\":\"" + key1 + "\"}}", "needs an activeKeyId");
        refused(TestKeyrings.json("v2", keys("v1", key1)), "activeKeyId must name one of its keys");
    }

    @Test
    @DisplayName("missing, empty or non-object keys are refused")
    void keysObject() {
        refused("{\"activeKeyId\":\"v1\"}", "non-empty \"keys\"");
        refused("{\"activeKeyId\":\"v1\",\"keys\":{}}", "non-empty \"keys\"");
        refused("{\"activeKeyId\":\"v1\",\"keys\":[\"" + key1 + "\"]}", "non-empty \"keys\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"V1", "v_1", "v 1", "", "a234567890123456789012345678901234"})
    @DisplayName("key ids outside ^[a-z0-9-]{1,32}$ are refused")
    void badKeyIds(String id) {
        refused(TestKeyrings.json(id, keys(id, key1)), "key ids must match");
    }

    @Test
    @DisplayName("a key that is not Base64, not standard Base64, unpadded, or not exactly 32 bytes is refused")
    void badKeys() {
        refused(TestKeyrings.json("v1", keys("v1", "not base64!")), "key \"v1\" must be standard Base64 of exactly 32 bytes");
        String urlSafe = key1.replace('+', '-').replace('/', '_');
        if (!urlSafe.equals(key1)) {
            refused(TestKeyrings.json("v1", keys("v1", urlSafe)), "must be standard Base64");
        }
        refused(TestKeyrings.json("v1", keys("v1", key1.substring(0, 43))), "must be standard Base64"); // no padding
        refused(TestKeyrings.json("v1", keys("v1", Base64.getEncoder().encodeToString(new byte[16]))), "exactly 32 bytes");
        refused(TestKeyrings.json("v1", keys("v1", Base64.getEncoder().encodeToString(new byte[33]))), "exactly 32 bytes");
        refused("{\"activeKeyId\":\"v1\",\"keys\":{\"v1\":32}}", "must be standard Base64");
        // One bad key spoils the whole keyring, even if it is not the active one.
        refused(TestKeyrings.json("v1", keys("v1", key1, "v0", "AAAA")), "key \"v0\"");
    }
}
