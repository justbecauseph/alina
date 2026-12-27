package town.lampas.alina.storage;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.resources.Identifier;

/**
 * One rumour row in {@code alina.rumour}. Soft-deleted statuses ({@link RumourStatus#SILENCED},
 * {@link RumourStatus#MODERATED}, {@link RumourStatus#ROTATED}, {@link RumourStatus#EXPIRED}) preserve full staff
 * audit history.
 */
public record StoredRumour(
        UUID id,
        Identifier circuitId,
        String anchorKey,
        String originLabel,
        UUID authorUuid,
        String authorNameSnapshot,
        boolean anonymous,
        String body,
        Optional<UUID> originRumourId,
        int hopCount,
        RumourStatus status,
        Optional<UUID> silencedByUuid,
        Optional<Instant> silencedAt,
        Optional<String> moderatedBy,
        Optional<String> moderationReason,
        Optional<Instant> moderatedAt,
        Instant createdAt,
        Instant expiresAt) {

    public StoredRumour {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(circuitId, "circuitId");
        Objects.requireNonNull(anchorKey, "anchorKey");
        Objects.requireNonNull(originLabel, "originLabel");
        Objects.requireNonNull(authorUuid, "authorUuid");
        Objects.requireNonNull(authorNameSnapshot, "authorNameSnapshot");
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(originRumourId, "originRumourId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(silencedByUuid, "silencedByUuid");
        Objects.requireNonNull(silencedAt, "silencedAt");
        Objects.requireNonNull(moderatedBy, "moderatedBy");
        Objects.requireNonNull(moderationReason, "moderationReason");
        Objects.requireNonNull(moderatedAt, "moderatedAt");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (hopCount < 0) {
            throw new IllegalArgumentException("hopCount must not be negative, was " + hopCount);
        }
    }

    /** The root origin rumour id: {@code originRumourId} for spread copies, else {@code id} itself. */
    public UUID rootOriginId() {
        return originRumourId.orElse(id);
    }

    /** True when this rumour is currently active and has not expired at {@code now}. */
    public boolean isActiveAt(Instant now) {
        return status == RumourStatus.ACTIVE && expiresAt.isAfter(now);
    }

    /** Returns the effective status at {@code now}, treating past-expiry {@code ACTIVE} rows as {@code EXPIRED}. */
    public RumourStatus effectiveStatusAt(Instant now) {
        return (status == RumourStatus.ACTIVE && !expiresAt.isAfter(now)) ? RumourStatus.EXPIRED : status;
    }

    /** Copy with an updated status (for cache/view projection). */
    public StoredRumour withStatus(RumourStatus nextStatus) {
        return new StoredRumour(
                id,
                circuitId,
                anchorKey,
                originLabel,
                authorUuid,
                authorNameSnapshot,
                anonymous,
                body,
                originRumourId,
                hopCount,
                nextStatus,
                silencedByUuid,
                silencedAt,
                moderatedBy,
                moderationReason,
                moderatedAt,
                createdAt,
                expiresAt);
    }

    /** Copy marked {@link RumourStatus#SILENCED}. */
    public StoredRumour silenced(UUID byUuid, Instant at) {
        return new StoredRumour(
                id,
                circuitId,
                anchorKey,
                originLabel,
                authorUuid,
                authorNameSnapshot,
                anonymous,
                body,
                originRumourId,
                hopCount,
                RumourStatus.SILENCED,
                Optional.of(byUuid),
                Optional.of(at),
                moderatedBy,
                moderationReason,
                moderatedAt,
                createdAt,
                expiresAt);
    }

    /** Copy marked {@link RumourStatus#MODERATED}. */
    public StoredRumour moderated(String by, Optional<String> reason, Instant at) {
        return new StoredRumour(
                id,
                circuitId,
                anchorKey,
                originLabel,
                authorUuid,
                authorNameSnapshot,
                anonymous,
                body,
                originRumourId,
                hopCount,
                RumourStatus.MODERATED,
                silencedByUuid,
                silencedAt,
                Optional.of(by),
                reason,
                Optional.of(at),
                createdAt,
                expiresAt);
    }
}
