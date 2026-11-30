package com.swiftdrop.webhook.service;

import com.swiftdrop.webhook.domain.repository.EndpointSecretRepository;
import com.swiftdrop.webhook.domain.repository.EndpointSecretRepository.PlaintextSecret;
import com.swiftdrop.webhook.domain.repository.EndpointSecretRepository.StoredSecret;
import com.swiftdrop.webhook.security.EncryptedSecret;
import com.swiftdrop.webhook.security.SecretCipher;
import com.swiftdrop.webhook.security.SecretKeyring;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Keeps every stored signing secret encrypted under the keyring's active key.
 *
 * <p><b>At startup</b>, after Flyway and before the web server, the RabbitMQ listener or the delivery worker start
 * ({@link SmartInitializingSingleton}):</p>
 * <ol>
 *   <li>Refuse to start if a stored secret uses a key id that is not in the keyring (a key removed too early, or the
 *       wrong keyring): that would make those endpoints unusable.</li>
 *   <li>Encrypt every legacy plaintext secret with the active key and clear the plaintext (V5 upgrade).</li>
 *   <li>Re-encrypt every secret still under an older key with the active key (key rotation).</li>
 * </ol>
 * <p>Re-encryption also runs every {@code webhook.secrets.reencrypt-interval}, to catch secrets an old replica wrote
 * during a rolling update.</p>
 *
 * <p><b>Safety.</b> Each row is rewritten on its own with a compare-and-swap on its current stored form
 * ({@link EndpointSecretRepository}): the plaintext secret never changes, a crash or failure half-way leaves every
 * row either in its old form (still readable, since the old key is still in the keyring) or its new one, a second
 * replica doing the same work simply loses the swap, and running it again only finds what is left. A row that
 * cannot be decrypted is logged by endpoint id and left untouched. Keys are never removed here; removing an old key
 * from the keyring is an operator step, after this has moved every secret off it.</p>
 */
@Slf4j
@Component
public class EndpointSecretMaintenance implements SmartInitializingSingleton {

    static final int BATCH = 100;

    private final EndpointSecretRepository repository;
    private final SecretCipher cipher;
    private final SecretKeyring keyring;

    public EndpointSecretMaintenance(EndpointSecretRepository repository, SecretCipher cipher, SecretKeyring keyring) {
        this.repository = repository;
        this.cipher = cipher;
        this.keyring = keyring;
    }

    /** What one pass did. */
    public record Result(int encryptedPlaintext, int reencrypted, int failed) {
    }

    @Override
    public void afterSingletonsInstantiated() {
        requireKnownKeyIds();
        Result result = run();
        log.info("Webhook signing secrets at startup: {} plaintext encrypted, {} re-encrypted to key {}, {} failed; "
                        + "{} still under other keys", result.encryptedPlaintext(), result.reencrypted(),
                keyring.activeKeyId(), result.failed(), notUnderActiveKey());
    }

    @Scheduled(fixedDelayString = "${webhook.secrets.reencrypt-interval:10m}",
            initialDelayString = "${webhook.secrets.reencrypt-interval:10m}")
    public void scheduledReencryption() {
        try {
            Result result = run();
            if (result.encryptedPlaintext() + result.reencrypted() + result.failed() > 0) {
                log.info("Webhook signing secrets: {} plaintext encrypted, {} re-encrypted to key {}, {} failed",
                        result.encryptedPlaintext(), result.reencrypted(), keyring.activeKeyId(), result.failed());
            }
        } catch (RuntimeException failure) {
            // Scheduler boundary: the next run tries again; rows already moved stay moved.
            log.error("Webhook signing secret re-encryption failed ({}); will retry", failure.getClass().getSimpleName());
        }
    }

    /** Fails if any stored secret uses a key id missing from the keyring. Ids are not secret; keys never appear. */
    public void requireKnownKeyIds() {
        List<String> unknown = repository.keyIdsInUse().stream().filter(id -> !keyring.contains(id)).toList();
        if (!unknown.isEmpty()) {
            throw new IllegalStateException("Stored webhook signing secrets use key id(s) " + unknown + " that are not in "
                    + SecretKeyring.ENV + " (keyIds=" + keyring.keyIds() + "). Restore the missing key(s); never remove "
                    + "a key while secrets still use it");
        }
    }

    /** One full pass: encrypt plaintext rows, then move rows under older keys to the active key. */
    public Result run() {
        int encrypted = 0, reencrypted = 0, failed = 0;

        UUID after = null;
        for (List<PlaintextSecret> page; !(page = repository.plaintextAfter(after, BATCH)).isEmpty(); ) {
            for (PlaintextSecret row : page) {
                after = row.endpointId();
                if (repository.encryptPlaintext(row.endpointId(), row.secret(), cipher.encrypt(row.endpointId(), row.secret()))) {
                    encrypted++;
                }
            }
        }

        String active = keyring.activeKeyId();
        after = null;
        for (List<StoredSecret> page; !(page = repository.notUnderAfter(active, after, BATCH)).isEmpty(); ) {
            for (StoredSecret row : page) {
                after = row.endpointId();
                String secret;
                try {
                    secret = cipher.decrypt(row.endpointId(), row.secret());
                } catch (SecretCipher.SecretDecryptionException unreadable) {
                    failed++;
                    log.error("Webhook signing secret of endpoint {} (key {}) cannot be decrypted and was left as it is",
                            row.endpointId(), row.secret().keyId());
                    continue;
                }
                EncryptedSecret replacement = cipher.encrypt(row.endpointId(), secret);
                if (repository.replace(row.endpointId(), row.secret(), replacement)) {
                    reencrypted++;
                }
            }
        }
        return new Result(encrypted, reencrypted, failed);
    }

    /** Secrets not yet under the active key (plaintext or an older key). */
    public int notUnderActiveKey() {
        int plaintext = repository.countUnder(null);
        int other = 0;
        for (String id : repository.keyIdsInUse()) {
            if (!id.equals(keyring.activeKeyId())) {
                other += repository.countUnder(id);
            }
        }
        return plaintext + other;
    }
}
