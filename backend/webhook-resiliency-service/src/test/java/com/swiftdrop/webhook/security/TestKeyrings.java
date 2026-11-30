package com.swiftdrop.webhook.security;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Keyrings for tests, made from fresh random keys on every run (no key is ever committed). */
public final class TestKeyrings {

    private static final SecureRandom RANDOM = new SecureRandom();

    private TestKeyrings() {
    }

    /** A new standard-Base64 32-byte key. */
    public static String randomKey() {
        byte[] key = new byte[SecretKeyring.KEY_BYTES];
        RANDOM.nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    /** {@code {"activeKeyId":active,"keys":{...}}} with the given id → Base64 key entries. */
    public static String json(String active, Map<String, String> keys) {
        return "{\"activeKeyId\":\"" + active + "\",\"keys\":{" + keys.entrySet().stream()
                .map(e -> "\"" + e.getKey() + "\":\"" + e.getValue() + "\"").collect(Collectors.joining(",")) + "}}";
    }

    /** A keyring whose only key is {@code id}, with a random key. */
    public static String single(String id) {
        Map<String, String> keys = new LinkedHashMap<>();
        keys.put(id, randomKey());
        return json(id, keys);
    }

    /** A ready cipher over a fresh single-key keyring. */
    public static SecretCipher cipher() {
        return new SecretCipher(SecretKeyring.parse(single("v1")));
    }
}
