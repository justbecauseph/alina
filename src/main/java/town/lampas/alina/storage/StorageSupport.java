package town.lampas.alina.storage;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Rules both {@link AlinaStorage} implementations apply, so they return the same results. Instants keep only the
 * microsecond, which is the precision of PostgreSQL's {@code timestamptz}. Text may not contain a NUL character, which
 * PostgreSQL's {@code text} and {@code jsonb} cannot store. Schema names are checked because the PostgreSQL backend puts
 * them into SQL text.
 */
final class StorageSupport {
    private static final Pattern SCHEMA_NAME = Pattern.compile("[a-z_][a-z0-9_]{0,62}");

    /** How long a closing storage lets its queued work run before it drops the rest. */
    static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(10);

    /** The period of a trade purchase limit that applies per character, not per day. */
    static final String CHARACTER_PERIOD = "character";

    private StorageSupport() {}

    static Instant micros(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MICROS);
    }

    static Optional<Instant> micros(Optional<Instant> instant) {
        return instant.map(StorageSupport::micros);
    }

    static AchievementState micros(AchievementState achievement) {
        return new AchievementState(achievement.achievementId(), achievement.tier(), achievement.earnCount(),
                micros(achievement.lastEarnedAt()), micros(achievement.availableAt()));
    }

    static void requireNoNul(String text, String what) {
        if (text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(what + " contains a NUL character, which storage cannot hold");
        }
    }

    static void requireNonNegative(int value, String what) {
        if (value < 0) {
            throw new IllegalArgumentException(what + " must not be negative, was " + value);
        }
    }

    /** A reserve of the experience market is at least 1, as the database checks it. */
    /** The newest experience market ticks storage keeps: the rate chart shows the last of these changes. */
    static final int MARKET_TICKS_KEPT = 64;

    static void requireReserve(long value, String what) {
        if (value < 1) {
            throw new IllegalArgumentException(what + " must be at least 1, was " + value);
        }
    }

    static boolean isSchemaName(String name) {
        return SCHEMA_NAME.matcher(name).matches();
    }

    /** The text a column holds for an enum constant: its name in lowercase, as {@code active} or {@code turn_in}. */
    static String stored(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    /** The enum constant a column's text names. Fails for text that names none. */
    static <E extends Enum<E>> E fromStored(Class<E> type, String text) {
        return Enum.valueOf(type, text.toUpperCase(Locale.ROOT));
    }

    /**
     * The operation as storage keeps it: reward JSON in canonical form, instants truncated to the microsecond, and no
     * NUL character in its text.
     *
     * @throws IllegalArgumentException when the reward is not JSON, or the text holds a NUL character
     */
    static Operation normalised(Operation operation) {
        requireNoNul(operation.worldId(), "worldId");
        return new Operation(
                operation.operationId(),
                operation.characterId(),
                operation.kind(),
                operation.subjectId(),
                operation.tier(),
                operation.revisionId(),
                operation.worldId(),
                CanonicalJson.of(operation.rewardJson()),
                operation.reputationDelta(),
                normalised(operation.effect()),
                micros(operation.createdAt()));
    }

    /**
     * The effect as storage keeps it. A trade's detail is in canonical form, as the reward is, because PostgreSQL's jsonb
     * reorders the keys of an object: both backends then return the same text. A trade's market deltas are kept as given.
     */
    static OperationEffect normalised(OperationEffect effect) {
        return switch (effect) {
            case OperationEffect.CommissionSettled settled -> new OperationEffect.CommissionSettled(
                    settled.commissionId(), settled.status(), micros(settled.cooldownUntil()));
            case OperationEffect.AchievementEarned earned -> new OperationEffect.AchievementEarned(
                    earned.achievementId(), earned.tier(), micros(earned.availableAt()));
            case OperationEffect.TradeSettled trade -> {
                for (OperationEffect.TradeSettled.Purchase purchase : trade.purchases()) {
                    requireNoNul(purchase.offerId(), "offerId");
                }
                yield new OperationEffect.TradeSettled(trade.shopId(), trade.tradeDay(), trade.aurPaid(),
                        trade.purchases(), CanonicalJson.of(trade.detailJson()),
                        trade.marketPoints(), trade.marketAur());
            }
            case OperationEffect.RumourFeeSettled rumour -> {
                requireNoNul(rumour.action(), "action");
                yield rumour;
            }
        };
    }

    static StoredRumour normalised(StoredRumour rumour) {
        requireNoNul(rumour.anchorKey(), "anchorKey");
        requireNoNul(rumour.originLabel(), "originLabel");
        requireNoNul(rumour.authorNameSnapshot(), "authorNameSnapshot");
        requireNoNul(rumour.body(), "body");
        rumour.moderatedBy().ifPresent(by -> requireNoNul(by, "moderatedBy"));
        rumour.moderationReason().ifPresent(reason -> requireNoNul(reason, "moderationReason"));
        return new StoredRumour(
                rumour.id(),
                rumour.circuitId(),
                rumour.anchorKey(),
                rumour.originLabel(),
                rumour.authorUuid(),
                rumour.authorNameSnapshot(),
                rumour.anonymous(),
                rumour.body(),
                rumour.originRumourId(),
                rumour.hopCount(),
                rumour.status(),
                rumour.silencedByUuid(),
                micros(rumour.silencedAt()),
                rumour.moderatedBy(),
                rumour.moderationReason(),
                micros(rumour.moderatedAt()),
                micros(rumour.createdAt()),
                micros(rumour.expiresAt()));
    }

    static RumourMute normalised(RumourMute mute) {
        requireNoNul(mute.mutedBy(), "mutedBy");
        mute.reason().ifPresent(reason -> requireNoNul(reason, "reason"));
        return new RumourMute(
                mute.playerUuid(),
                mute.mutedBy(),
                mute.reason(),
                micros(mute.mutedAt()),
                micros(mute.expiresAt()));
    }
}
