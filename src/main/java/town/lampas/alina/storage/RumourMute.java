package town.lampas.alina.storage;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** A player rumour mute stored in {@code alina.rumour_mute}. Empty {@code expiresAt} means permanent until unmuted. */
public record RumourMute(
        UUID playerUuid,
        String mutedBy,
        Optional<String> reason,
        Instant mutedAt,
        Optional<Instant> expiresAt) {

    public RumourMute {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(mutedBy, "mutedBy");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(mutedAt, "mutedAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    /** True when the mute is still active at {@code now}. */
    public boolean isActiveAt(Instant now) {
        return expiresAt.isEmpty() || expiresAt.get().isAfter(now);
    }
}
