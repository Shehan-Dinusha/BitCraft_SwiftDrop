package com.swiftdrop.webhook.service;

import com.swiftdrop.webhook.domain.entity.WebhookEndpoint;
import com.swiftdrop.webhook.security.EncryptedSecret;
import com.swiftdrop.webhook.security.SecretCipher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * The only way the application stores or reads a merchant's signing secret (Step 15). The secret is encrypted with
 * the keyring's active key before it reaches the entity, and decrypted only where a request is signed (delivery and
 * Test Ping). The HMAC signing secret itself is unchanged: this is encryption at rest, not a new secret.
 */
@Service
@RequiredArgsConstructor
public class EndpointSecretService {

    private final SecretCipher cipher;

    /** Encrypts {@code plaintext} into the endpoint (whose endpoint id must already be set). */
    public void seal(WebhookEndpoint endpoint, String plaintext) {
        EncryptedSecret encrypted = cipher.encrypt(endpoint.getEndpointId(), plaintext);
        endpoint.setSecretKeyId(encrypted.keyId());
        endpoint.setSecretNonce(encrypted.nonce());
        endpoint.setSecretCiphertext(encrypted.ciphertext());
    }

    /**
     * The plaintext signing secret, for signing one request. No plaintext fallback: a row the startup step has not
     * encrypted, or one that fails authentication, is a {@link SecretCipher.SecretDecryptionException}.
     */
    public String signingSecret(WebhookEndpoint endpoint) {
        return cipher.decrypt(endpoint.getEndpointId(), new EncryptedSecret(endpoint.getSecretKeyId(),
                endpoint.getSecretNonce(), endpoint.getSecretCiphertext()));
    }
}
