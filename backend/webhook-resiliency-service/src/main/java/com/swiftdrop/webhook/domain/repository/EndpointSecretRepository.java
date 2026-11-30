package com.swiftdrop.webhook.domain.repository;

import com.swiftdrop.webhook.security.EncryptedSecret;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.List;
import java.util.UUID;

/**
 * Bulk access to stored signing secrets for the startup encryption of legacy plaintext rows and for key rotation.
 * Every write is a compare-and-swap on the row's current form, so concurrent replicas, repeated runs and a crash
 * half-way through never corrupt a secret: a row is either still in its old form or fully in its new one.
 */
@Repository
public class EndpointSecretRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public EndpointSecretRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A legacy row whose secret is still plaintext. */
    public record PlaintextSecret(UUID endpointId, String secret) {
        @Override
        public String toString() {
            return "PlaintextSecret[endpointId=" + endpointId + "]";
        }
    }

    /** An encrypted row, with its current stored form. */
    public record StoredSecret(UUID endpointId, EncryptedSecret secret) {
    }

    /** Key ids used by stored secrets. */
    public List<String> keyIdsInUse() {
        return jdbc.queryForList("""
                SELECT DISTINCT secret_key_id FROM webhook_endpoints WHERE secret_key_id IS NOT NULL ORDER BY 1
                """, new MapSqlParameterSource(), String.class);
    }

    /** How many secrets are stored under {@code keyId}, or in plaintext when it is null. */
    public int countUnder(String keyId) {
        String sql = keyId == null
                ? "SELECT count(*) FROM webhook_endpoints WHERE secret_ciphertext IS NULL"
                : "SELECT count(*) FROM webhook_endpoints WHERE secret_key_id = :keyId";
        Integer count = jdbc.queryForObject(sql, new MapSqlParameterSource("keyId", keyId), Integer.class);
        return count == null ? 0 : count;
    }

    /** Up to {@code limit} plaintext rows after {@code after} (endpoint id order; null for the first page). */
    public List<PlaintextSecret> plaintextAfter(UUID after, int limit) {
        return jdbc.query("""
                SELECT endpoint_id, secret_key FROM webhook_endpoints
                WHERE secret_ciphertext IS NULL AND secret_key IS NOT NULL
                  AND (CAST(:after AS uuid) IS NULL OR endpoint_id > CAST(:after AS uuid))
                ORDER BY endpoint_id
                LIMIT :limit
                """, new MapSqlParameterSource().addValue("after", after, Types.OTHER).addValue("limit", limit),
                (rs, i) -> new PlaintextSecret(rs.getObject("endpoint_id", UUID.class), rs.getString("secret_key")));
    }

    /** Up to {@code limit} rows not under {@code activeKeyId}, after {@code after} (null for the first page). */
    public List<StoredSecret> notUnderAfter(String activeKeyId, UUID after, int limit) {
        return jdbc.query("""
                SELECT endpoint_id, secret_key_id, secret_nonce, secret_ciphertext FROM webhook_endpoints
                WHERE secret_ciphertext IS NOT NULL AND secret_key_id <> :active
                  AND (CAST(:after AS uuid) IS NULL OR endpoint_id > CAST(:after AS uuid))
                ORDER BY endpoint_id
                LIMIT :limit
                """, new MapSqlParameterSource().addValue("active", activeKeyId).addValue("after", after, Types.OTHER)
                        .addValue("limit", limit),
                (rs, i) -> new StoredSecret(rs.getObject("endpoint_id", UUID.class), new EncryptedSecret(
                        rs.getString("secret_key_id"), rs.getBytes("secret_nonce"), rs.getBytes("secret_ciphertext"))));
    }

    /** Replaces a plaintext secret with its encryption, only if the row still holds exactly that plaintext. */
    public boolean encryptPlaintext(UUID endpointId, String expectedPlaintext, EncryptedSecret encrypted) {
        return jdbc.update("""
                UPDATE webhook_endpoints
                SET secret_key = NULL, secret_key_id = :keyId, secret_nonce = :nonce, secret_ciphertext = :ciphertext
                WHERE endpoint_id = :endpointId AND secret_ciphertext IS NULL AND secret_key = :expected
                """, encrypted(encrypted).addValue("endpointId", endpointId, Types.OTHER)
                .addValue("expected", expectedPlaintext)) == 1;
    }

    /** Replaces one encrypted form with another, only if the row still holds exactly {@code expected}. */
    public boolean replace(UUID endpointId, EncryptedSecret expected, EncryptedSecret replacement) {
        return jdbc.update("""
                UPDATE webhook_endpoints
                SET secret_key_id = :keyId, secret_nonce = :nonce, secret_ciphertext = :ciphertext
                WHERE endpoint_id = :endpointId AND secret_key_id = :expectedKeyId
                  AND secret_nonce = :expectedNonce AND secret_ciphertext = :expectedCiphertext
                """, encrypted(replacement).addValue("endpointId", endpointId, Types.OTHER)
                .addValue("expectedKeyId", expected.keyId())
                .addValue("expectedNonce", expected.nonce(), Types.BINARY)
                .addValue("expectedCiphertext", expected.ciphertext(), Types.BINARY)) == 1;
    }

    private static MapSqlParameterSource encrypted(EncryptedSecret secret) {
        return new MapSqlParameterSource()
                .addValue("keyId", secret.keyId())
                .addValue("nonce", secret.nonce(), Types.BINARY)
                .addValue("ciphertext", secret.ciphertext(), Types.BINARY);
    }
}
