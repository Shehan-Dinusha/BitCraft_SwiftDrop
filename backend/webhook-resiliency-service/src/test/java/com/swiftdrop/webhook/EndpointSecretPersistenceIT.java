package com.swiftdrop.webhook;

import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.security.CallerContext;
import com.swiftdrop.webhook.domain.entity.WebhookEndpoint;
import com.swiftdrop.webhook.domain.repository.EndpointSecretRepository;
import com.swiftdrop.webhook.domain.repository.WebhookEndpointRepository;
import com.swiftdrop.webhook.dto.CreateWebhookEndpointRequest;
import com.swiftdrop.webhook.dto.WebhookEndpointCreatedResponse;
import com.swiftdrop.webhook.security.EncryptedSecret;
import com.swiftdrop.webhook.security.SecretCipher;
import com.swiftdrop.webhook.security.SecretKeyring;
import com.swiftdrop.webhook.security.TestKeyrings;
import com.swiftdrop.webhook.service.EndpointSecretMaintenance;
import com.swiftdrop.webhook.service.EndpointSecretService;
import com.swiftdrop.webhook.service.WebhookSubscriptionService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The encrypted secret columns under real JPA/Hibernate and PostgreSQL (R4 review finding F1). JPA writes them only
 * when an endpoint is created; an ordinary entity save (a status change, a description edit) must never write back
 * the form it loaded, because re-encryption may have replaced it meanwhile. The running application has keyring
 * {@code v1}+{@code v2} with {@code v2} active, as during a key rotation.
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EndpointSecretPersistenceIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private final String keyV1 = TestKeyrings.randomKey();
    private final String keyV2 = TestKeyrings.randomKey();
    private final UUID merchant = UUID.randomUUID();
    private final CallerContext owner = new CallerContext(UUID.randomUUID(), UserRole.MERCHANT, merchant, null);

    private ConfigurableApplicationContext context;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private WebhookEndpointRepository endpoints;
    private EndpointSecretService secrets;
    /** Writes on its own connection, outside the application's transactions: a second replica. */
    private EndpointSecretRepository otherReplica;
    /** A cipher holding only v1, to create rows encrypted under the old key. */
    private SecretCipher v1Only;
    private SecretCipher rotating;

    @BeforeAll
    void start() {
        Map<String, String> both = new LinkedHashMap<>();
        both.put("v1", keyV1);
        both.put("v2", keyV2);
        String keyring = TestKeyrings.json("v2", both);
        context = new SpringApplicationBuilder(WebhookResiliencyApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.rabbitmq.listener.simple.auto-startup=false",
                "--webhook.delivery.worker-enabled=false",
                "--webhook.secrets.keyring=" + keyring,
                "--spring.main.banner-mode=off",
                "--logging.level.root=WARN");
        jdbc = context.getBean(JdbcTemplate.class);
        tx = context.getBean(TransactionTemplate.class);
        endpoints = context.getBean(WebhookEndpointRepository.class);
        secrets = context.getBean(EndpointSecretService.class);
        otherReplica = new EndpointSecretRepository(new NamedParameterJdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())));
        v1Only = new SecretCipher(SecretKeyring.parse(TestKeyrings.json("v1", Map.of("v1", keyV1))));
        rotating = new SecretCipher(SecretKeyring.parse(keyring));
    }

    @AfterAll
    void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE webhook_delivery_attempts, webhook_deliveries, webhook_endpoints CASCADE");
    }

    /** An endpoint of {@link #merchant} whose secret is stored under v1, as before a rotation. */
    private UUID endpointUnderV1(String secret) {
        UUID id = UUID.randomUUID();
        EncryptedSecret sealed = v1Only.encrypt(id, secret);
        jdbc.update("INSERT INTO webhook_endpoints(endpoint_id, merchant_id, target_url, secret_key_id, secret_nonce, "
                        + "secret_ciphertext, description) VALUES (?,?,?,?,?,?,?)",
                id, merchant, "https://8.8.8.8/hook", sealed.keyId(), sealed.nonce(), sealed.ciphertext(), "before");
        return id;
    }

    private EncryptedSecret stored(UUID id) {
        return jdbc.queryForObject("SELECT secret_key_id, secret_nonce, secret_ciphertext FROM webhook_endpoints "
                + "WHERE endpoint_id = ?", (rs, i) -> new EncryptedSecret(rs.getString(1), rs.getBytes(2), rs.getBytes(3)), id);
    }

    private String decryptedThroughJpa(UUID id) {
        return secrets.signingSecret(endpoints.findByEndpointId(id).orElseThrow());
    }

    @Test
    @DisplayName("F1: a status change saved after a concurrent re-encryption keeps the re-encrypted form")
    void ordinarySaveCannotOverwriteAConcurrentReencryption() {
        UUID id = endpointUnderV1("whsec_race");
        EncryptedSecret underV1 = stored(id);
        EncryptedSecret underV2 = rotating.encrypt(id, "whsec_race");

        tx.executeWithoutResult(status -> {
            WebhookEndpoint loaded = endpoints.findByEndpointId(id).orElseThrow(); // holds the v1 form
            // Meanwhile another replica re-encrypts the row and commits.
            assertThat(otherReplica.replace(id, underV1, underV2)).isTrue();
            loaded.setActive(false);
            endpoints.save(loaded); // flushed at commit
        });

        assertThat(jdbc.queryForObject("SELECT is_active FROM webhook_endpoints WHERE endpoint_id = ?", Boolean.class, id))
                .isFalse(); // the status change itself was saved
        assertThat(stored(id)).isEqualTo(underV2); // and did not write the v1 form back
        assertThat(decryptedThroughJpa(id)).isEqualTo("whsec_race");
    }

    @Test
    @DisplayName("F1: changing the secret fields on a loaded entity is never written by an update")
    void entityChangesToSecretColumnsAreNotWritten() {
        UUID id = endpointUnderV1("whsec_fixed");
        EncryptedSecret before = stored(id);

        tx.executeWithoutResult(status -> {
            WebhookEndpoint loaded = endpoints.findByEndpointId(id).orElseThrow();
            loaded.setSecretKeyId("v2");
            loaded.setSecretNonce(new byte[12]);
            loaded.setSecretCiphertext(new byte[40]);
            loaded.setDescription("after");
            endpoints.save(loaded);
        });

        assertThat(jdbc.queryForObject("SELECT description FROM webhook_endpoints WHERE endpoint_id = ?", String.class, id))
                .isEqualTo("after");
        assertThat(stored(id)).isEqualTo(before);
        assertThat(decryptedThroughJpa(id)).isEqualTo("whsec_fixed");
    }

    @Test
    @DisplayName("creating an endpoint still stores its secret encrypted, under the active key")
    void creationStoresTheEncryptedSecret() {
        WebhookEndpointCreatedResponse created = context.getBean(WebhookSubscriptionService.class).createEndpoint(
                new CreateWebhookEndpointRequest(null, "https://8.8.8.8/hook", "parcel.status.changed", "new"), owner);
        UUID id = created.endpoint().endpointId();

        EncryptedSecret row = stored(id);
        assertThat(row.keyId()).isEqualTo("v2");
        assertThat(row.nonce()).hasSize(12);
        assertThat(jdbc.queryForObject("SELECT secret_key FROM webhook_endpoints WHERE endpoint_id = ?", String.class, id)).isNull();
        assertThat(rotating.decrypt(id, row)).isEqualTo(created.signingSecret());
        assertThat(decryptedThroughJpa(id)).isEqualTo(created.signingSecret());
    }

    @Test
    @DisplayName("re-encryption still moves rows to the active key, and later status changes keep them there")
    void reencryptionStillWorksAndSurvivesStatusChanges() {
        UUID id = endpointUnderV1("whsec_rotated");

        EndpointSecretMaintenance.Result result = context.getBean(EndpointSecretMaintenance.class).run();

        assertThat(result.reencrypted()).isEqualTo(1);
        EncryptedSecret underV2 = stored(id);
        assertThat(underV2.keyId()).isEqualTo("v2");
        WebhookSubscriptionService service = context.getBean(WebhookSubscriptionService.class);
        assertThat(service.toggleEndpointActive(id, false, owner).active()).isFalse();
        assertThat(service.toggleEndpointActive(id, true, owner).active()).isTrue();
        assertThat(stored(id)).isEqualTo(underV2);
        assertThat(decryptedThroughJpa(id)).isEqualTo("whsec_rotated");
        assertThat(service.getEndpoint(id, owner).toString()).doesNotContain("whsec_");
        assertThat(service.listEndpoints(null, owner)).singleElement()
                .satisfies(view -> assertThat(view.toString()).doesNotContain("whsec_"));
    }
}
