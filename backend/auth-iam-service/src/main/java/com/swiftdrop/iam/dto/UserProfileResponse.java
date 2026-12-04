package com.swiftdrop.iam.dto;

import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.contracts.enums.UserRole;
import com.swiftdrop.contracts.enums.UserStatus;
import com.swiftdrop.iam.domain.entity.InviteEmailStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Safe public representation of a platform account.")
public record UserProfileResponse(
        UUID id,
        String username,
        String email,
        String phone,
        String firstName,
        String lastName,
        UserRole role,
        SriLankanDistrict district,
        UUID merchantId,
        UserStatus status,
        @Schema(description = "True once the email address has been verified.") boolean emailVerified,
        Instant lastLoginAt,
        Instant createdAt,
        @Schema(description = "When the profile picture last changed; null when there is none. The picture is served by GET /api/v1/users/me/avatar.")
        Instant avatarUpdatedAt,
        @Schema(description = "True while a staff account has not yet accepted its email invite.")
        boolean invitePending,
        @Schema(description = "When the pending invite link expires; null when no invite is pending.")
        Instant inviteExpiresAt,
        @Schema(description = "What became of the pending invite's email; null when no invite is pending or it predates tracking.",
                nullable = true)
        InviteEmailStatus inviteEmailStatus
) {
}
