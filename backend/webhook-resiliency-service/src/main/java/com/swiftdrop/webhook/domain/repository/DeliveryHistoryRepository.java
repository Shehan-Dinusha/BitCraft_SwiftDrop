package com.swiftdrop.webhook.domain.repository;

import com.swiftdrop.webhook.domain.entity.AttemptErrorClass;
import com.swiftdrop.webhook.domain.entity.WebhookDeliveryAttempt;
import com.swiftdrop.webhook.domain.entity.WebhookDeliveryStatus;
import com.swiftdrop.webhook.dto.DeliveryHistoryResponse;
import com.swiftdrop.webhook.service.DlqFailureClassifier;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only view of every delivery (originals and replays, in any state) with its latest attempt. {@code merchantId}
 * is the tenant filter; null means every merchant and is for administrators only (the service decides). Nothing
 * here selects the payload, the target URL, the stored response body or lease columns.
 */
@Repository
public class DeliveryHistoryRepository {

    /** Optional filters; each is ignored when null. */
    public record Filter(UUID merchantId, WebhookDeliveryStatus status, UUID endpointId, UUID orderId) {
    }

    private static final String FROM = """
            FROM webhook_deliveries d
            JOIN inbound_events ev ON ev.event_id = d.inbound_event_id
            """;

    private static final String WHERE = """
            WHERE (CAST(:merchantId AS uuid) IS NULL OR d.merchant_id = CAST(:merchantId AS uuid))
              AND (CAST(:status AS varchar) IS NULL OR d.status = CAST(:status AS varchar))
              AND (CAST(:endpointId AS uuid) IS NULL OR d.endpoint_id = CAST(:endpointId AS uuid))
              AND (CAST(:orderId AS uuid) IS NULL OR ev.order_id = CAST(:orderId AS uuid))
            """;

    private static final String SELECT = """
            SELECT d.delivery_id, d.endpoint_id, d.status, d.attempt_count, d.next_attempt_at,
                   d.replay_of_delivery_id, d.created_at, d.updated_at,
                   ev.event_id, ev.event_type, ev.order_id, ev.occurred_at, map.tracking_number,
                   last.http_status_code, last.error_class, last.is_success
            """ + FROM + """
            LEFT JOIN order_merchant_map map ON map.order_id = ev.order_id
            LEFT JOIN LATERAL (
                SELECT a.http_status_code, a.error_class, a.is_success
                FROM webhook_delivery_attempts a
                WHERE a.delivery_id = d.delivery_id
                ORDER BY a.attempt_number DESC LIMIT 1) last ON TRUE
            """ + WHERE;

    private static final RowMapper<DeliveryHistoryResponse> ROW = DeliveryHistoryRepository::map;

    private final NamedParameterJdbcTemplate jdbc;

    public DeliveryHistoryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Newest delivery first; ties broken by id so pages never overlap. */
    public List<DeliveryHistoryResponse> page(Filter filter, int page, int size) {
        return jdbc.query(SELECT + " ORDER BY d.created_at DESC, d.delivery_id DESC LIMIT :limit OFFSET :offset",
                params(filter)
                        .addValue("limit", size, Types.INTEGER)
                        .addValue("offset", (long) page * size, Types.BIGINT), ROW);
    }

    public long count(Filter filter) {
        Long total = jdbc.queryForObject("SELECT count(*) " + FROM + WHERE, params(filter), Long.class);
        return total == null ? 0 : total;
    }

    public Optional<DeliveryHistoryResponse> find(UUID deliveryId, UUID merchantId) {
        return jdbc.query(SELECT + " AND d.delivery_id = :deliveryId",
                params(new Filter(merchantId, null, null, null)).addValue("deliveryId", deliveryId, Types.OTHER), ROW)
                .stream().findFirst();
    }

    /**
     * The attempts of one delivery, first attempt first. Test pings and legacy attempts have no delivery id and never
     * appear here. The stored response body and payload columns are not read; {@code error_message} is read only so
     * that the API mapper can classify it, never returned as it is.
     */
    public List<WebhookDeliveryAttempt> attempts(UUID deliveryId) {
        return jdbc.query("""
                SELECT attempt_id, delivery_id, endpoint_id, merchant_id, event_type, http_status_code,
                       attempt_number, is_success, error_class, error_message, latency_ms, attempted_at
                FROM webhook_delivery_attempts
                WHERE delivery_id = :deliveryId
                ORDER BY attempt_number
                """, new MapSqlParameterSource("deliveryId", deliveryId), (rs, row) -> {
            String storedClass = rs.getString("error_class");
            return WebhookDeliveryAttempt.builder()
                    .attemptId(rs.getObject("attempt_id", UUID.class))
                    .deliveryId(rs.getObject("delivery_id", UUID.class))
                    .endpointId(rs.getObject("endpoint_id", UUID.class))
                    .merchantId(rs.getObject("merchant_id", UUID.class))
                    .eventType(rs.getString("event_type"))
                    .httpStatusCode(rs.getObject("http_status_code", Integer.class))
                    .attemptNumber(rs.getInt("attempt_number"))
                    .success(rs.getBoolean("is_success"))
                    .errorClass(storedClass == null ? null : AttemptErrorClass.valueOf(storedClass))
                    .errorMessage(rs.getString("error_message"))
                    .latencyMs(rs.getObject("latency_ms", Integer.class))
                    .attemptedAt(instant(rs, "attempted_at"))
                    .build();
        });
    }

    private static MapSqlParameterSource params(Filter filter) {
        return new MapSqlParameterSource()
                .addValue("merchantId", filter.merchantId(), Types.OTHER)
                .addValue("status", filter.status() == null ? null : filter.status().name(), Types.VARCHAR)
                .addValue("endpointId", filter.endpointId(), Types.OTHER)
                .addValue("orderId", filter.orderId(), Types.OTHER);
    }

    private static DeliveryHistoryResponse map(ResultSet rs, int row) throws SQLException {
        WebhookDeliveryStatus status = WebhookDeliveryStatus.valueOf(rs.getString("status"));
        Integer httpStatus = rs.getObject("http_status_code", Integer.class);
        Boolean lastSucceeded = rs.getObject("is_success", Boolean.class);
        AttemptErrorClass errorClass = null;
        String errorMessage = null;
        if (Boolean.FALSE.equals(lastSucceeded)) {
            String storedClass = rs.getString("error_class");
            var failure = DlqFailureClassifier.describe(
                    storedClass == null ? AttemptErrorClass.UNKNOWN : AttemptErrorClass.valueOf(storedClass), httpStatus);
            errorClass = failure.errorClass();
            errorMessage = failure.summary();
        }
        boolean waiting = status == WebhookDeliveryStatus.PENDING || status == WebhookDeliveryStatus.RETRY;
        return new DeliveryHistoryResponse(
                rs.getObject("delivery_id", UUID.class),
                rs.getObject("endpoint_id", UUID.class),
                rs.getObject("event_id", UUID.class),
                rs.getString("event_type"),
                rs.getObject("order_id", UUID.class),
                rs.getString("tracking_number"),
                status,
                rs.getInt("attempt_count"),
                waiting ? instant(rs, "next_attempt_at") : null,
                httpStatus,
                errorClass,
                errorMessage,
                rs.getObject("replay_of_delivery_id", UUID.class),
                instant(rs, "occurred_at"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
