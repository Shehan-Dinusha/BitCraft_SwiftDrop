package com.swiftdrop.webhook.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** AES-256-GCM at rest: round trip, fresh nonces, authentication, and decryption by the stored key id. */
class SecretCipherTest {

    private static final String SECRET = "whsec_" + "ab".repeat(32);

    private final String keyV1 = TestKeyrings.randomKey();
    private final String keyV2 = TestKeyrings.randomKey();
    private final UUID endpoint = UUID.randomUUID();

    private SecretCipher cipher(String active, String... idThenKey) {
        Map<String, String> keys = new LinkedHashMap<>();
        for (int i = 0; i < idThenKey.length; i += 2) {
            keys.put(idThenKey[i], idThenKey[i + 1]);
        }
        return new SecretCipher(SecretKeyring.parse(TestKeyrings.json(active, keys)));
    }

    private static byte[] flip(byte[] bytes, int index) {
        byte[] copy = bytes.clone();
        copy[index] ^= 0x01;
        return copy;
    }

    private void rejected(SecretCipher cipher, UUID endpointId, EncryptedSecret stored) {
        assertThatThrownBy(() -> cipher.decrypt(endpointId, stored))
                .isInstanceOf(SecretCipher.SecretDecryptionException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(SECRET).doesNotContain(keyV1));
    }

    @Test
    @DisplayName("a secret encrypts under the active key and decrypts back to exactly the same text")
    void roundTrip() {
        SecretCipher cipher = cipher("v1", "v1", keyV1);

        EncryptedSecret stored = cipher.encrypt(endpoint, SECRET);

        assertThat(stored.keyId()).isEqualTo("v1");
        assertThat(stored.nonce()).hasSize(12);
        assertThat(stored.ciphertext()).hasSize(SECRET.length() + 16); // GCM: same length plus the 16-byte tag
        assertThat(new String(stored.ciphertext(), java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("whsec_");
        assertThat(cipher.decrypt(endpoint, stored)).isEqualTo(SECRET);
        assertThat(stored.toString()).doesNotContain(SECRET);
    }

    @Test
    @DisplayName("encrypting the same secret again gives a new nonce and a different ciphertext")
    void freshNonceEveryTime() {
        SecretCipher cipher = cipher("v1", "v1", keyV1);
        Set<String> nonces = new HashSet<>(), ciphertexts = new HashSet<>();

        for (int i = 0; i < 200; i++) {
            EncryptedSecret stored = cipher.encrypt(endpoint, SECRET);
            nonces.add(java.util.HexFormat.of().formatHex(stored.nonce()));
            ciphertexts.add(java.util.HexFormat.of().formatHex(stored.ciphertext()));
            assertThat(cipher.decrypt(endpoint, stored)).isEqualTo(SECRET);
        }

        assertThat(nonces).hasSize(200);
        assertThat(ciphertexts).hasSize(200);
    }

    @Test
    @DisplayName("a changed ciphertext byte, a changed tag or a changed nonce fails authentication")
    void tamperingIsRejected() {
        SecretCipher cipher = cipher("v1", "v1", keyV1);
        EncryptedSecret stored = cipher.encrypt(endpoint, SECRET);
        byte[] ciphertext = stored.ciphertext();

        rejected(cipher, endpoint, new EncryptedSecret("v1", stored.nonce(), flip(ciphertext, 0)));
        rejected(cipher, endpoint, new EncryptedSecret("v1", stored.nonce(), flip(ciphertext, ciphertext.length - 1))); // tag
        rejected(cipher, endpoint, new EncryptedSecret("v1", flip(stored.nonce(), 5), ciphertext));
        byte[] truncated = java.util.Arrays.copyOf(ciphertext, ciphertext.length - 1);
        rejected(cipher, endpoint, new EncryptedSecret("v1", stored.nonce(), truncated));
    }

    @Test
    @DisplayName("a nonce of the wrong length, a missing part, or a ciphertext no longer than the tag is rejected")
    void malformedIsRejected() {
        SecretCipher cipher = cipher("v1", "v1", keyV1);
        EncryptedSecret stored = cipher.encrypt(endpoint, SECRET);

        rejected(cipher, endpoint, new EncryptedSecret("v1", new byte[11], stored.ciphertext()));
        rejected(cipher, endpoint, new EncryptedSecret("v1", new byte[16], stored.ciphertext()));
        rejected(cipher, endpoint, new EncryptedSecret("v1", null, stored.ciphertext()));
        rejected(cipher, endpoint, new EncryptedSecret("v1", stored.nonce(), null));
        rejected(cipher, endpoint, new EncryptedSecret(null, stored.nonce(), stored.ciphertext()));
        rejected(cipher, endpoint, new EncryptedSecret("v1", stored.nonce(), new byte[16]));
        rejected(cipher, null, stored);
        rejected(cipher, endpoint, null);
    }

    @Test
    @DisplayName("a key id that is not in the keyring is rejected")
    void unknownKeyId() {
        EncryptedSecret stored = cipher("v1", "v1", keyV1).encrypt(endpoint, SECRET);
        SecretCipher withoutV1 = cipher("v2", "v2", keyV2);

        assertThatThrownBy(() -> withoutV1.decrypt(endpoint, stored))
                .isInstanceOf(SecretCipher.SecretDecryptionException.class)
                .hasMessageContaining("key id that is not in WEBHOOK_SECRET_KEYRING");
    }

    @Test
    @DisplayName("a ciphertext is bound to its endpoint and key id: moved or relabelled, it fails")
    void associatedDataBindsEndpointAndKeyId() {
        SecretCipher both = cipher("v1", "v1", keyV1, "v2", keyV1); // same key material under two ids
        EncryptedSecret stored = both.encrypt(endpoint, SECRET);

        rejected(both, UUID.randomUUID(), stored);
        rejected(both, endpoint, new EncryptedSecret("v2", stored.nonce(), stored.ciphertext()));
    }

    @Test
    @DisplayName("after rotation, new secrets use the new active key and old ones still decrypt with their own key")
    void olderKeysStillDecrypt() {
        EncryptedSecret underV1 = cipher("v1", "v1", keyV1).encrypt(endpoint, SECRET);
        SecretCipher rotated = cipher("v2", "v1", keyV1, "v2", keyV2);

        assertThat(rotated.decrypt(endpoint, underV1)).isEqualTo(SECRET);
        EncryptedSecret underV2 = rotated.encrypt(endpoint, SECRET);
        assertThat(underV2.keyId()).isEqualTo("v2");
        assertThat(rotated.decrypt(endpoint, underV2)).isEqualTo(SECRET);
        // The wrong key under the right id fails authentication instead of producing garbage.
        rejected(cipher("v1", "v1", keyV2), endpoint, underV1);
    }

    @Test
    @DisplayName("an empty secret or a missing endpoint id is not encrypted")
    void encryptRejectsBadInput() {
        SecretCipher cipher = cipher("v1", "v1", keyV1);
        assertThatThrownBy(() -> cipher.encrypt(endpoint, "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.encrypt(endpoint, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.encrypt(null, SECRET)).isInstanceOf(IllegalArgumentException.class);
        assertThat(cipher.activeKeyId()).isEqualTo("v1");
        assertThat(cipher.knows("v1")).isTrue();
        assertThat(cipher.knows("v9")).isFalse();
    }
}
