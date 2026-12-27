package town.lampas.alina.storage;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.resources.Identifier;

/**
 * Durable storage for the Tavern Rumour Mill (RUMOUR-MILL-PLAN §5). Every method is asynchronous and completes off the
 * server thread; callers hop back with {@code server.execute(...)} before touching game state.
 */
public interface RumourStorage {

    /** All currently active, unexpired rumours across every board, newest first ({@code created_at DESC, id DESC}). */
    CompletableFuture<List<StoredRumour>> loadActiveRumours(Instant now);

    /**
     * Lists rumours for staff commands and Management RPCs, newest first. When {@code status} is empty, returns all
     * statuses (projecting past-expiry {@code ACTIVE} rows as {@link RumourStatus#EXPIRED}).
     */
    CompletableFuture<List<StoredRumour>> listRumours(
            Optional<Identifier> circuitId, Optional<RumourStatus> status, Instant now, int limit);

    /** Loads a single rumour by exact UUID. */
    CompletableFuture<Optional<StoredRumour>> loadRumour(UUID rumourId);

    /** Finds rumours whose UUID text starts with {@code prefix} (case-insensitive), newest first, up to {@code limit}. */
    CompletableFuture<List<StoredRumour>> findRumoursByIdPrefix(String prefix, int limit);

    /**
     * Inserts a new {@code ACTIVE} rumour and, if its {@code (circuit_id, anchor_key)} board now holds more than
     * {@code maxActivePerBoard} active unexpired rumours, marks the oldest excess active rumours {@code ROTATED} in the
     * same transaction. Completes with the rotated rumour ids.
     */
    CompletableFuture<List<UUID>> insertRumourAndRotate(StoredRumour rumour, int maxActivePerBoard, Instant now);

    /**
     * Marks one active rumour {@link RumourStatus#SILENCED} on its own board only (spread copies elsewhere remain
     * untouched). Completes with true when the row transitioned from {@code ACTIVE} to {@code SILENCED}.
     */
    CompletableFuture<Boolean> silenceRumour(UUID rumourId, UUID silencedByUuid, Instant silencedAt);

    /**
     * Marks a rumour {@link RumourStatus#MODERATED}. When {@code cascade} is true, also moderates every rumour sharing
     * the same root origin ({@code id = rootId OR origin_rumour_id = rootId}). Completes with the ids transitioned to
     * {@code MODERATED}.
     */
    CompletableFuture<List<UUID>> moderateRumour(
            UUID rumourId, boolean cascade, String moderatedBy, Optional<String> reason, Instant moderatedAt);

    /** Marks past-expiry {@code ACTIVE} rows as {@link RumourStatus#EXPIRED}. Completes with the count updated. */
    CompletableFuture<Integer> expireRumours(Instant now);

    /** Loads a player's heard rumours, remembered rumours and recent per-circuit post times in one snapshot. */
    CompletableFuture<PlayerRumourState> loadPlayerRumourState(UUID playerUuid, Instant now);

    /** Records that {@code playerUuid} has unlocked {@code rumourId} (idempotent). */
    CompletableFuture<Void> markRumourHeard(UUID playerUuid, UUID rumourId, Instant heardAt);

    /**
     * Remembers {@code rumourId} for {@code playerUuid}, updating {@code remembered_at} if already present, and prunes
     * the oldest remembered entries beyond {@code maxRemembered} in one transaction.
     */
    CompletableFuture<Void> rememberRumour(UUID playerUuid, UUID rumourId, Instant rememberedAt, int maxRemembered);

    /** Loads all active mutes (permanent or {@code expires_at > now}). */
    CompletableFuture<Map<UUID, RumourMute>> loadActiveMutes(Instant now);

    /** Inserts or replaces a player's mute. */
    CompletableFuture<Void> upsertMute(RumourMute mute);

    /** Removes a player's mute, completing with true if a row existed. */
    CompletableFuture<Boolean> deleteMute(UUID playerUuid);
}
