package com.swiftdrop.webhook.config;

import com.swiftdrop.webhook.security.SecretCipher;
import com.swiftdrop.webhook.security.SecretKeyring;
import com.swiftdrop.webhook.security.WebhookSecretProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The keyring and cipher for merchant signing secrets. A missing or invalid {@code WEBHOOK_SECRET_KEYRING} fails
 * bean creation, so the service refuses to start (no plaintext fallback, no generated key).
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(WebhookSecretProperties.class)
public class SecretEncryptionConfig {

    @Bean
    public SecretKeyring secretKeyring(WebhookSecretProperties properties) {
        SecretKeyring keyring = SecretKeyring.parse(properties.keyring());
        log.info("Webhook secret keyring loaded: activeKeyId={} keyIds={}", keyring.activeKeyId(), keyring.keyIds());
        return keyring;
    }

    @Bean
    public SecretCipher secretCipher(SecretKeyring keyring) {
        return new SecretCipher(keyring);
    }
}
