package com.swiftdrop.webhook.security;

import java.util.Arrays;

/**
 * A signing secret as stored: the id of the key that encrypted it, the 12-byte GCM nonce, and the ciphertext with
 * its 16-byte authentication tag appended (the JDK's AES/GCM output).
 */
public record EncryptedSecret(String keyId, byte[] nonce, byte[] ciphertext) {

    public EncryptedSecret {
        nonce = nonce == null ? null : nonce.clone();
        ciphertext = ciphertext == null ? null : ciphertext.clone();
    }

    @Override
    public byte[] nonce() {
        return nonce == null ? null : nonce.clone();
    }

    @Override
    public byte[] ciphertext() {
        return ciphertext == null ? null : ciphertext.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EncryptedSecret that && java.util.Objects.equals(keyId, that.keyId)
                && Arrays.equals(nonce, that.nonce) && Arrays.equals(ciphertext, that.ciphertext);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * java.util.Objects.hashCode(keyId) + Arrays.hashCode(nonce)) + Arrays.hashCode(ciphertext);
    }

    /** Never prints the bytes. */
    @Override
    public String toString() {
        return "EncryptedSecret[keyId=" + keyId + "]";
    }
}
