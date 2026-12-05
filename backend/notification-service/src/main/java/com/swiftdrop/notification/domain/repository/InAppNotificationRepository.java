package com.swiftdrop.notification.domain.repository;

import com.swiftdrop.notification.domain.entity.InAppNotification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A user's inbox is their personal rows plus the rows of their team audiences. Callers always pass a
 * non-empty {@code audiences} collection (use a placeholder when the user belongs to no team).
 */
public interface InAppNotificationRepository extends JpaRepository<InAppNotification, Long> {

    List<InAppNotification> findByUserIdOrderByCreatedAtDesc(UUID userId);

    @Query("SELECT n FROM InAppNotification n WHERE n.userId = :userId OR n.audience IN :audiences "
            + "ORDER BY n.createdAt DESC")
    List<InAppNotification> findInbox(@Param("userId") UUID userId, @Param("audiences") Collection<String> audiences);

    @Query("SELECT n FROM InAppNotification n WHERE n.id = :id AND (n.userId = :userId OR n.audience IN :audiences)")
    Optional<InAppNotification> findInInbox(@Param("id") Long id, @Param("userId") UUID userId,
                                            @Param("audiences") Collection<String> audiences);

    @Query("SELECT COUNT(n) FROM InAppNotification n WHERE n.read = false "
            + "AND (n.userId = :userId OR n.audience IN :audiences)")
    long countUnreadInInbox(@Param("userId") UUID userId, @Param("audiences") Collection<String> audiences);

    /**
     * Writes a grouped team row, or adds one to the entry with the same audience and key: its count goes up,
     * its body becomes {@code groupedBody} with {@code {count}} filled in, and it is unread again. One statement,
     * so two events of the same visit handled at once still make one entry.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "INSERT INTO in_app_notifications (audience, notification_type, title, body, tracking_number, read, "
            + "created_at, group_key, group_count) "
            + "VALUES (:audience, :type, :title, :body, :trackingNumber, false, now(), :groupKey, 1) "
            + "ON CONFLICT (audience, group_key) WHERE group_key IS NOT NULL DO UPDATE SET "
            + "group_count = in_app_notifications.group_count + 1, "
            + "body = replace(:groupedBody, '{count}', CAST(in_app_notifications.group_count + 1 AS TEXT)), "
            + "read = false", nativeQuery = true)
    int upsertGroupedTeamRow(@Param("audience") String audience, @Param("type") String type, @Param("title") String title,
                             @Param("body") String body, @Param("trackingNumber") String trackingNumber,
                             @Param("groupKey") String groupKey, @Param("groupedBody") String groupedBody);

    Optional<InAppNotification> findByAudienceAndGroupKey(String audience, String groupKey);

    @Modifying
    @Query("UPDATE InAppNotification n SET n.read = true WHERE n.read = false "
            + "AND (n.userId = :userId OR n.audience IN :audiences)")
    int markInboxRead(@Param("userId") UUID userId, @Param("audiences") Collection<String> audiences);
}
