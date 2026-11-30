package com.swiftdrop.webhook.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Encryption of merchant signing secrets at rest ({@code webhook.secrets.*}).
 *
 * @param keyring            {@code WEBHOOK_SECRET_KEYRING} (see {@link SecretKeyring}); required, no default
 * @param reencryptInterval  how often secrets still under an older key are moved to the active key (they are also
 *                           moved at startup)
 */
@ConfigurationProperties(prefix = "webhook.secrets")
public record WebhookSecretProperties(
        String keyring,
        @DefaultValue("10m") Duration reencryptInterval
) {
    /** Never prints the keyring. */
    @Override
    public String toString() {
        return "WebhookSecretProperties[keyring=<redacted>, reencryptInterval=" + reencryptInterval + "]";
    }
}
