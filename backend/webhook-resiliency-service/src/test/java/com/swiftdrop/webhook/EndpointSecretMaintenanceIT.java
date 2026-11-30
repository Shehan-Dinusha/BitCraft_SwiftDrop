package com.swiftdrop.webhook;

import com.swiftdrop.webhook.domain.repository.EndpointSecretRepository;
import com.swiftdrop.webhook.security.EncryptedSecret;
import com.swiftdrop.webhook.security.SecretCipher;
import com.swiftdrop.webhook.security.SecretKeyring;
import com.swiftdrop.webhook.security.TestKeyrings;
import com.swiftdrop.webhook.service.EndpointSecretMaintenance;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Startup encryption of legacy plaintext secrets, the unknown-key-id check and key rotation, against real PostgreSQL
 * with the V5 schema. Each "deploy" is a new keyring + cipher + maintenance over the same database, as a restart with
 * a changed {@code WEBHOOK_SECRET_KEYRING} would be.
 */
@Testcontainers
class EndpointSecretMaintenanceIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static JdbcTemplate jdbc;
    private static EndpointSecretRepository repository;

    private final String keyV1 = TestKeyrings.randomKey();
    private final String keyV2 = TestKeyrings.randomKey();

    @BeforeAll
    static void migrate() {
        var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        repository = new EndpointSecretRepository(new NamedParameterJdbcTemplate(dataSource));
    }

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE webhook_delivery_attempts, webhook_deliveries, webhook_endpoints CASCADE");
    }

    /** One deployment: a keyring and what is built from it. */
    private record Deploy(SecretKeyring keyring, SecretCipher cipher, EndpointSecretMaintenance maintenance) {
    }

    private Deploy deploy(String active, String... idThenKey) {
        Map<String, String> keys = new LinkedHashMap<>();
        for (int i = 0; i < idThenKey.length; i += 2) {
            keys.put(idThenKey[i], idThenKey[i + 1]);
        }
        SecretKeyring keyring = SecretKeyring.parse(TestKeyrings.json(active, keys));
        SecretCipher cipher = new SecretCipher(keyring);
        return new Deploy(keyring, cipher, new EndpointSecretMaintenance(repository, cipher, keyring));
    }

    private static UUID plaintextEndpoint(String secret) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO webhook_endpoints(endpoint_id, merchant_id, target_url, secret_key) VALUES (?,?,?,?)",
                id, UUID.randomUUID(), "https://shop.example.com/hook", secret);
        return id;
    }

    private static UUID encryptedEndpoint(SecretCipher cipher, String secret) {
        UUID id = UUID.randomUUID();
        EncryptedSecret sealed = cipher.encrypt(id, secret);
        jdbc.update("INSERT INTO webhook_endpoints(endpoint_id, merchant_id, target_url, secret_key_id, secret_nonce, "
                        + "secret_ciphertext) VALUES (?,?,?,?,?,?)",
                id, UUID.randomUUID(), "https://shop.example.com/hook", sealed.keyId(), sealed.nonce(), sealed.ciphertext());
        return id;
    }

    private static EncryptedSecret stored(UUID endpoint) {
        return jdbc.queryForObject("SELECT secret_key_id, secret_nonce, secret_ciphertext FROM webhook_endpoints "
                + "WHERE endpoint_id = ?", (rs, i) -> new EncryptedSecret(rs.getString(1), rs.getBytes(2), rs.getBytes(3)), endpoint);
    }

    private static String plaintextColumn(UUID endpoint) {
        return jdbc.queryForObject("SELECT secret_key FROM webhook_endpoints WHERE endpoint_id = ?", String.class, endpoint);
    }

    // ---- V5 upgrade: plaintext → encrypted ------------------------------------------------------------------------

    @Test
    @DisplayName("startup encrypts every legacy plaintext secret with the active key and clears the plaintext")
    void plaintextSecretsAreEncryptedAtStartup() {
        List<UUID> legacy = List.of(plaintextEndpoint("whsec_one"), plaintextEndpoint("whsec_two"), plaintextEndpoint("whsec_three"));
        Deploy v1 = deploy("v1", "v1", keyV1);

        v1.maintenance().afterSingletonsInstantiated();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM webhook_endpoints WHERE secret_key IS NOT NULL", Integer.class)).isZero();
        assertThat(v1.cipher().decrypt(legacy.get(0), stored(legacy.get(0)))).isEqualTo("whsec_one");
        assertThat(v1.cipher().decrypt(legacy.get(1), stored(legacy.get(1)))).isEqualTo("whsec_two");
        assertThat(v1.cipher().decrypt(legacy.get(2), stored(legacy.get(2)))).isEqualTo("whsec_three");
        for (UUID id : legacy) {
            assertThat(stored(id).keyId()).isEqualTo("v1");
            assertThat(new String(stored(id).ciphertext(), StandardCharsets.ISO_8859_1)).doesNotContain("whsec_");
        }
        assertThat(v1.maintenance().notUnderActiveKey()).isZero();
        // Running again changes nothing.
        EncryptedSecret before = stored(legacy.get(0));
        assertThat(v1.maintenance().run()).isEqualTo(new EndpointSecretMaintenance.Result(0, 0, 0));
        assertThat(stored(legacy.get(0))).isEqualTo(before);
    }

    @Test
    @DisplayName("more rows than one batch are all encrypted")
    void manyRowsAcrossBatches() {
        for (int i = 0; i < 250; i++) {
            plaintextEndpoint("whsec_" + i);
        }
        Deploy v1 = deploy("v1", "v1", keyV1);

        assertThat(v1.maintenance().run().encryptedPlaintext()).isEqualTo(250);
        assertThat(repository.countUnder(null)).isZero();
        assertThat(repository.countUnder("v1")).isEqualTo(250);
    }

    @Test
    @DisplayName("a plaintext row changed between read and write is not overwritten (compare-and-swap)")
    void plaintextSwapIsConditional() {
        UUID id = plaintextEndpoint("whsec_original");
        Deploy v1 = deploy("v1", "v1", keyV1);
        EncryptedSecret ofOriginal = v1.cipher().encrypt(id, "whsec_original");
        jdbc.update("UPDATE webhook_endpoints SET secret_key = 'whsec_changed' WHERE endpoint_id = ?", id);

        assertThat(repository.encryptPlaintext(id, "whsec_original", ofOriginal)).isFalse();

        assertThat(plaintextColumn(id)).isEqualTo("whsec_changed");
    }

    // ---- fail-fast on a missing key ------------------------------------------------------------------------------

    @Test
    @DisplayName("startup refuses a keyring that lacks a key id still used by a stored secret, and changes nothing")
    void unknownKeyIdStopsStartup() {
        UUID underV1 = encryptedEndpoint(deploy("v1", "v1", keyV1).cipher(), "whsec_kept");
        UUID plaintext = plaintextEndpoint("whsec_waiting");
        EncryptedSecret before = stored(underV1);
        Deploy withoutV1 = deploy("v2", "v2", keyV2);

        assertThatThrownBy(() -> withoutV1.maintenance().afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("[v1]")
                .hasMessageContaining("not in WEBHOOK_SECRET_KEYRING")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(keyV1).doesNotContain(keyV2));

        assertThat(stored(underV1)).isEqualTo(before);
        assertThat(plaintextColumn(plaintext)).isEqualTo("whsec_waiting");
    }

    // ---- key rotation --------------------------------------------------------------------------------------------

    @Test
    @DisplayName("rotation: add v2, make it active, and the next start moves every secret to v2 unchanged")
    void rotationReencryptsToTheActiveKeyPreservingSecrets() {
        Deploy v1 = deploy("v1", "v1", keyV1);
        UUID a = encryptedEndpoint(v1.cipher(), "whsec_a");
        UUID b = encryptedEndpoint(v1.cipher(), "whsec_b");

        // Step 1 of the runbook: v2 added, v1 still active. Nothing moves; both deployments read everything.
        Deploy added = deploy("v1", "v1", keyV1, "v2", keyV2);
        added.maintenance().afterSingletonsInstantiated();
        assertThat(stored(a).keyId()).isEqualTo("v1");

        // Step 2: v2 active. New secrets use v2; startup moves the old ones.
        Deploy switched = deploy("v2", "v1", keyV1, "v2", keyV2);
        UUID fresh = encryptedEndpoint(switched.cipher(), "whsec_fresh");
        assertThat(stored(fresh).keyId()).isEqualTo("v2");
        EncryptedSecret aUnderV1 = stored(a);
        assertThat(switched.cipher().decrypt(a, aUnderV1)).isEqualTo("whsec_a"); // old key still reads it

        switched.maintenance().afterSingletonsInstantiated();

        for (UUID id : List.of(a, b, fresh)) {
            assertThat(stored(id).keyId()).isEqualTo("v2");
        }
        assertThat(switched.cipher().decrypt(a, stored(a))).isEqualTo("whsec_a");
        assertThat(switched.cipher().decrypt(b, stored(b))).isEqualTo("whsec_b");
        assertThat(switched.cipher().decrypt(fresh, stored(fresh))).isEqualTo("whsec_fresh");
        assertThat(stored(a)).isNotEqualTo(aUnderV1);
        assertThat(repository.countUnder("v1")).isZero();
        assertThat(switched.maintenance().notUnderActiveKey()).isZero();

        // Repeating it is a no-op.
        EncryptedSecret settled = stored(a);
        assertThat(switched.maintenance().run()).isEqualTo(new EndpointSecretMaintenance.Result(0, 0, 0));
        assertThat(stored(a)).isEqualTo(settled);

        // Step 4: v1 removed. Startup accepts it, because nothing uses v1 any more.
        Deploy removed = deploy("v2", "v2", keyV2);
        removed.maintenance().afterSingletonsInstantiated();
        assertThat(removed.cipher().decrypt(a, stored(a))).isEqualTo("whsec_a");
    }

    @Test
    @DisplayName("a secret that cannot be decrypted is skipped and left as it is; the others still move")
    void unreadableRowDoesNotStopOrCorruptTheOthers() {
        Deploy v1 = deploy("v1", "v1", keyV1);
        UUID good = encryptedEndpoint(v1.cipher(), "whsec_good");
        UUID broken = encryptedEndpoint(v1.cipher(), "whsec_broken");
        byte[] corrupt = stored(broken).ciphertext();
        corrupt[0] ^= 0x01;
        jdbc.update("UPDATE webhook_endpoints SET secret_ciphertext = ? WHERE endpoint_id = ?", corrupt, broken);
        EncryptedSecret brokenBefore = stored(broken);
        Deploy switched = deploy("v2", "v1", keyV1, "v2", keyV2);

        EndpointSecretMaintenance.Result result = switched.maintenance().run();

        assertThat(result).isEqualTo(new EndpointSecretMaintenance.Result(0, 1, 1));
        assertThat(stored(good).keyId()).isEqualTo("v2");
        assertThat(switched.cipher().decrypt(good, stored(good))).isEqualTo("whsec_good");
        assertThat(stored(broken)).isEqualTo(brokenBefore);
        // Every later run still finds it, and still leaves it alone.
        assertThat(switched.maintenance().run()).isEqualTo(new EndpointSecretMaintenance.Result(0, 0, 1));
        assertThat(stored(broken)).isEqualTo(brokenBefore);
    }

    @Test
    @DisplayName("an interrupted rotation leaves every row readable; the next run finishes it")
    void interruptedRotationIsResumable() {
        Deploy v1 = deploy("v1", "v1", keyV1);
        UUID first = encryptedEndpoint(v1.cipher(), "whsec_first");
        UUID second = encryptedEndpoint(v1.cipher(), "whsec_second");
        Deploy switched = deploy("v2", "v1", keyV1, "v2", keyV2);
        // Simulate a crash after one row: move only the first, as one pass would before dying.
        EncryptedSecret moved = switched.cipher().encrypt(first, "whsec_first");
        assertThat(repository.replace(first, stored(first), moved)).isTrue();

        // Mixed state: one row per key, both readable with the switched keyring.
        assertThat(switched.cipher().decrypt(first, stored(first))).isEqualTo("whsec_first");
        assertThat(switched.cipher().decrypt(second, stored(second))).isEqualTo("whsec_second");

        assertThat(switched.maintenance().run()).isEqualTo(new EndpointSecretMaintenance.Result(0, 1, 0));
        assertThat(stored(first)).isEqualTo(moved);
        assertThat(stored(second).keyId()).isEqualTo("v2");
        assertThat(switched.cipher().decrypt(second, stored(second))).isEqualTo("whsec_second");
    }

    @Test
    @DisplayName("a row rewritten by another replica between read and write is not overwritten (compare-and-swap)")
    void replaceIsConditional() {
        Deploy v1 = deploy("v1", "v1", keyV1);
        UUID id = encryptedEndpoint(v1.cipher(), "whsec_x");
        EncryptedSecret seen = stored(id);
        Deploy switched = deploy("v2", "v1", keyV1, "v2", keyV2);
        EncryptedSecret otherReplica = switched.cipher().encrypt(id, "whsec_x");
        assertThat(repository.replace(id, seen, otherReplica)).isTrue();

        assertThat(repository.replace(id, seen, switched.cipher().encrypt(id, "whsec_x"))).isFalse();

        assertThat(stored(id)).isEqualTo(otherReplica);
    }

    @Test
    @DisplayName("the scheduled pass does the same work and never throws")
    void scheduledPassReencrypts() {
        UUID id = encryptedEndpoint(deploy("v1", "v1", keyV1).cipher(), "whsec_s");
        Deploy switched = deploy("v2", "v1", keyV1, "v2", keyV2);

        switched.maintenance().scheduledReencryption();

        assertThat(stored(id).keyId()).isEqualTo("v2");
        assertThat(switched.cipher().decrypt(id, stored(id))).isEqualTo("whsec_s");
    }
}
