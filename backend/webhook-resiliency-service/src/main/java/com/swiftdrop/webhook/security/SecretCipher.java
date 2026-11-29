package com.swiftdrop.webhook.security;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.UUID;

/**
 * AES-256-GCM for merchant signing secrets at rest (JDK provider; no hand-made cryptography).
 *
 * <ul>
 *   <li>Encryption always uses the keyring's active key and a fresh random 96-bit nonce from {@link SecureRandom}.
 *       Random nonces keep the chance of a repeat negligible far beyond the number of secrets this service will
 *       ever encrypt under one key (NIST SP 800-38D allows 2^32 random-nonce encryptions per key).</li>
 *   <li>Decryption uses the key id stored with the secret, so secrets under an older key stay readable while
 *       that key is in the keyring.</li>
 *   <li>Associated data is {@code endpointId + ":" + keyId}: a ciphertext copied to another endpoint, or relabelled
 *       with another key id, fails authentication.</li>
 *   <li>Any failure (unknown key id, wrong nonce length, tampering, wrong key) is a
 *       {@link SecretDecryptionException} with a fixed message: nothing about the key, the secret or the bytes.</li>
 * </ul>
 */
public class SecretCipher {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    public static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeyring keyring;
    private final SecureRandom random;

    public SecretCipher(SecretKeyring keyring) {
        this(keyring, new SecureRandom());
    }

    SecretCipher(SecretKeyring keyring, SecureRandom random) {
        this.keyring = keyring;
        this.random = random;
    }

    public String activeKeyId() {
        return keyring.activeKeyId();
    }

    public boolean knows(String keyId) {
        return keyring.contains(keyId);
    }

    /** Encrypts {@code plaintext} for {@code endpointId} under the active key. */
    public EncryptedSecret encrypt(UUID endpointId, String plaintext) {
        if (endpointId == null || plaintext == null || plaintext.isEmpty()) {
            throw new IllegalArgumentException("An endpoint id and a non-empty secret are required");
        }
        String keyId = keyring.activeKeyId();
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keyring.key(keyId), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData(endpointId, keyId));
            return new EncryptedSecret(keyId, nonce, cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException impossible) {
            // AES-GCM is mandatory in every JDK; a failure here is an environment fault, never input-dependent.
            throw new IllegalStateException("AES-GCM encryption is unavailable", impossible);
        }
    }

    /** Decrypts a stored secret of {@code endpointId}, with the key named by its key id. */
    public String decrypt(UUID endpointId, EncryptedSecret stored) {
        if (endpointId == null || stored == null || stored.keyId() == null || stored.nonce() == null
                || stored.ciphertext() == null) {
            throw new SecretDecryptionException("The stored signing secret is incomplete");
        }
        if (!keyring.contains(stored.keyId())) {
            throw new SecretDecryptionException("The stored signing secret uses a key id that is not in "
                    + SecretKeyring.ENV);
        }
        byte[] nonce = stored.nonce();
        if (nonce.length != NONCE_BYTES || stored.ciphertext().length <= TAG_BITS / 8) {
            throw new SecretDecryptionException("The stored signing secret is malformed");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, keyring.key(stored.keyId()), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(associatedData(endpointId, stored.keyId()));
            return new String(cipher.doFinal(stored.ciphertext()), StandardCharsets.UTF_8);
        } catch (AEADBadTagException tampered) {
            throw new SecretDecryptionException("The stored signing secret failed authentication");
        } catch (GeneralSecurityException unusable) {
            throw new SecretDecryptionException("The stored signing secret could not be decrypted");
        }
    }

    private static byte[] associatedData(UUID endpointId, String keyId) {
        return (endpointId + ":" + keyId).getBytes(StandardCharsets.UTF_8);
    }

    /** A stored secret that cannot be read. Fixed messages only. */
    public static class SecretDecryptionException extends RuntimeException {
        public SecretDecryptionException(String message) {
            super(message);
        }
    }
}
