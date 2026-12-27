package town.lampas.alina.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;

/**
 * Stores Alina state in PostgreSQL through a HikariCP pool. Every call runs on a dedicated executor, never on the server
 * thread. The executor has as many threads as the pool has connections, so a task that starts work always gets a
 * connection. The pool's default schema is the configured schema, so the migrations and every query use unqualified
 * table names. Call {@link #migrate()} before first use.
 */
final class PostgresStorage implements AlinaStorage {
    /**
     * How long one read from the server may wait before the connection fails. A server that stops answering otherwise
     * holds its thread and connection forever. A {@code socketTimeout} in the {@code jdbc_url} overrides this, but not
     * the two server limits below, which are derived from this value.
     */
    private static final int SOCKET_TIMEOUT_SECONDS = 10;
    /**
     * How long a statement may wait for a lock before the server fails it. Below the socket timeout, so the server's
     * error reaches the client before the client's read fails. A failed statement is rolled back, so a write the client
     * has given up on cannot commit later, when the lock it waited on is released.
     */
    private static final int LOCK_TIMEOUT_SECONDS = SOCKET_TIMEOUT_SECONDS / 2;
    /** How long a statement may run before the server cancels it. Below the socket timeout, for the same reason. */
    private static final int STATEMENT_TIMEOUT_SECONDS = SOCKET_TIMEOUT_SECONDS - 2;
    /** A character read sees one snapshot, so its reputation, commissions and achievements agree. */
    private static final String SNAPSHOT = "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY";

    private static final String SELECT_REPUTATION = "SELECT reputation FROM character_state WHERE character_id = ?";
    private static final String UPSERT_REPUTATION = """
            INSERT INTO character_state (character_id, reputation, updated_at) VALUES (?, ?, ?)
            ON CONFLICT (character_id) DO UPDATE SET reputation = EXCLUDED.reputation, updated_at = EXCLUDED.updated_at
            """;
    private static final String ADD_REPUTATION = """
            INSERT INTO character_state (character_id, reputation, updated_at) VALUES (?, ?, ?)
            ON CONFLICT (character_id) DO UPDATE
                SET reputation = character_state.reputation + EXCLUDED.reputation, updated_at = EXCLUDED.updated_at
            RETURNING reputation
            """;
    private static final String SELECT_COMMISSIONS = """
            SELECT commission_id, status, progress, accepted_at, completed_at, cooldown_until, revision_id
            FROM commission_state WHERE character_id = ?
            """;
    private static final String ACCEPT_COMMISSION = """
            INSERT INTO commission_state
                (character_id, commission_id, status, progress, accepted_at, completed_at, cooldown_until, revision_id)
            VALUES (?, ?, 'active', 0, ?, NULL, NULL, ?)
            ON CONFLICT (character_id, commission_id) DO UPDATE SET
                status = 'active', progress = 0, accepted_at = EXCLUDED.accepted_at,
                completed_at = NULL, cooldown_until = NULL, revision_id = EXCLUDED.revision_id
            """;
    private static final String DELETE_ACTIVE_COMMISSION =
            "DELETE FROM commission_state WHERE character_id = ? AND commission_id = ? AND status = 'active'";
    private static final String DELETE_COMMISSION =
            "DELETE FROM commission_state WHERE character_id = ? AND commission_id = ?";
    private static final String SET_PROGRESS = """
            UPDATE commission_state SET progress = ?
            WHERE character_id = ? AND commission_id = ? AND status = 'active'
            """;
    private static final String SETTLE_COMMISSION = """
            INSERT INTO commission_state
                (character_id, commission_id, status, progress, accepted_at, completed_at, cooldown_until, revision_id)
            VALUES (?, ?, ?, 0, ?, ?, ?, ?)
            ON CONFLICT (character_id, commission_id) DO UPDATE SET
                status = EXCLUDED.status, progress = 0, completed_at = EXCLUDED.completed_at,
                cooldown_until = EXCLUDED.cooldown_until
            """;
    private static final String SELECT_ACHIEVEMENTS = """
            SELECT achievement_id, tier, earn_count, last_earned_at, available_at
            FROM achievement WHERE character_id = ?
            """;
    private static final String UPSERT_ACHIEVEMENT = """
            INSERT INTO achievement
                (character_id, achievement_id, tier, earn_count, last_earned_at, available_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (character_id, achievement_id) DO UPDATE SET
                tier = EXCLUDED.tier, earn_count = EXCLUDED.earn_count, last_earned_at = EXCLUDED.last_earned_at,
                available_at = EXCLUDED.available_at, updated_at = EXCLUDED.updated_at
            """;
    private static final String EARN_ACHIEVEMENT = """
            INSERT INTO achievement
                (character_id, achievement_id, tier, earn_count, last_earned_at, available_at, updated_at)
            VALUES (?, ?, ?, 1, ?, ?, ?)
            ON CONFLICT (character_id, achievement_id) DO UPDATE SET
                tier = GREATEST(achievement.tier, EXCLUDED.tier), earn_count = achievement.earn_count + 1,
                last_earned_at = EXCLUDED.last_earned_at,
                available_at = CASE WHEN achievement.tier > EXCLUDED.tier
                    THEN achievement.available_at ELSE EXCLUDED.available_at END,
                updated_at = EXCLUDED.updated_at
            """;
    private static final String DELETE_ACHIEVEMENT =
            "DELETE FROM achievement WHERE character_id = ? AND achievement_id = ?";
    private static final String SELECT_CRITERIA =
            "SELECT achievement_id, criterion, count FROM criterion_progress WHERE character_id = ?";
    private static final String UPSERT_CRITERION = """
            INSERT INTO criterion_progress (character_id, achievement_id, criterion, count, updated_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (character_id, achievement_id, criterion) DO UPDATE SET
                count = EXCLUDED.count, updated_at = EXCLUDED.updated_at
            """;
    private static final String DELETE_CRITERION = """
            DELETE FROM criterion_progress WHERE character_id = ? AND achievement_id = ? AND criterion = ?
            """;
    private static final String DELETE_CRITERIA_OF_ACHIEVEMENT =
            "DELETE FROM criterion_progress WHERE character_id = ? AND achievement_id = ?";
    private static final String ADD_TRADE_BUDGET = """
            INSERT INTO trade_budget (character_id, shop_id, trade_day, aur_paid, updated_at) VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (character_id, shop_id, trade_day) DO UPDATE SET
                aur_paid = trade_budget.aur_paid + EXCLUDED.aur_paid, updated_at = EXCLUDED.updated_at
            """;
    private static final String ADD_TRADE_PURCHASE = """
            INSERT INTO trade_purchase (character_id, shop_id, offer_id, period, count, updated_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (character_id, shop_id, offer_id, period) DO UPDATE SET
                count = trade_purchase.count + EXCLUDED.count, updated_at = EXCLUDED.updated_at
            """;
    /** The period text sorts as the dates do, since every period but {@code character} is an ISO date. */
    private static final String SELECT_TRADE_BUDGET =
            "SELECT shop_id, trade_day, aur_paid FROM trade_budget WHERE character_id = ? AND trade_day >= ?";
    private static final String SELECT_TRADE_PURCHASES = """
            SELECT shop_id, offer_id, period, count FROM trade_purchase
            WHERE character_id = ? AND (period = 'character' OR period >= ?)
            """;
    private static final String DELETE_TRADE_BUDGET_OF_DAY =
            "DELETE FROM trade_budget WHERE character_id = ? AND trade_day = ?";
    private static final String DELETE_TRADE_BUDGET_OF_SHOP_AND_DAY =
            "DELETE FROM trade_budget WHERE character_id = ? AND trade_day = ? AND shop_id = ?";

    private static final String SELECT_MARKET = "SELECT points, aur, restocked_day FROM experience_market WHERE id = 1";
    private static final String INSERT_MARKET = """
            INSERT INTO experience_market (id, points, aur, restocked_day, updated_at) VALUES (1, ?, ?, ?, ?)
            ON CONFLICT (id) DO NOTHING
            """;
    /**
     * A trade's change to the reserves, added exactly: the reserves are the sum of every delta, so a reserve may pass below 1
     * on the way. RETURNING gives the reserves after the change, for the tick. No row matches without a market, and then
     * nothing is returned. The stamp only moves forward.
     */
    private static final String ADD_MARKET_RESERVES = """
            UPDATE experience_market SET points = points + ?, aur = aur + ?, updated_at = GREATEST(updated_at, ?)
            WHERE id = 1 RETURNING points, aur
            """;
    /** A restock applies only while the stored day is before the day it restocks for, so it is applied once per day. */
    private static final String RESTOCK_MARKET = """
            UPDATE experience_market SET points = points + ?, aur = aur + ?,
                restocked_day = ?, updated_at = GREATEST(updated_at, ?)
            WHERE id = 1 AND restocked_day < ? RETURNING points, aur
            """;
    /** A staff adjustment: the deltas added exactly, and restocked_day kept. */
    private static final String ADJUST_MARKET = """
            UPDATE experience_market SET points = points + ?, aur = aur + ?, updated_at = GREATEST(updated_at, ?)
            WHERE id = 1 RETURNING points, aur
            """;
    private static final String INSERT_MARKET_TICK = """
            INSERT INTO experience_market_tick (points, aur, at) VALUES (?, ?, ?)
            """;
    /** Deletes every tick older than the newest MARKET_TICKS_KEPT. */
    private static final String PRUNE_MARKET_TICKS = """
            DELETE FROM experience_market_tick WHERE id IN (
                SELECT id FROM experience_market_tick ORDER BY id DESC OFFSET ?)
            """;
    private static final String SELECT_MARKET_TICKS =
            "SELECT points, aur, at FROM experience_market_tick ORDER BY id DESC LIMIT ?";
    private static final String SELECT_MARKET_TICKS_SINCE =
            "SELECT id, points, aur, at FROM experience_market_tick WHERE id > ? ORDER BY id ASC LIMIT ?";
    private static final String SELECT_TRADE_SUMMARY_OPERATIONS = """
            SELECT character_id, revision_id, effect
            FROM operation
            WHERE kind = 'trade'
              AND step IN ('recorded', 'settled')
              AND (effect->>'trade_day')::date >= ?
              AND (effect->>'trade_day')::date <= ?
            """;
    private static final String SELECT_TRADE_SUMMARY_OPERATIONS_BETWEEN = """
            SELECT character_id, revision_id, created_at, effect
            FROM operation
            WHERE kind = 'trade'
              AND step IN ('recorded', 'settled')
              AND created_at >= ?
              AND created_at <= ?
            """;
    private static final String SELECT_TRADE_SUMMARY_BUDGETS =
            "SELECT shop_id, aur_paid FROM trade_budget WHERE trade_day >= ? AND trade_day <= ?";
    private static final String SELECT_TRADE_HEALTH =
            "SELECT step, COUNT(*) FROM operation WHERE kind = 'trade' AND step IN ('recorded', 'reconcile') GROUP BY step";

    private static final String OPERATION_COLUMNS = "operation_id, character_id, kind, subject_id, tier, revision_id, "
            + "world_id, reward, reputation, effect, step, created_at, updated_at, note";
    private static final String INSERT_OPERATION = """
            INSERT INTO operation (operation_id, character_id, kind, subject_id, tier, revision_id, world_id, reward,
                reputation, effect, step, created_at, updated_at, note)
            VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb), ?, ?, ?, ?)
            ON CONFLICT (operation_id) DO NOTHING
            """;
    private static final String SELECT_OPERATION =
            "SELECT " + OPERATION_COLUMNS + " FROM operation WHERE operation_id = ?";
    private static final String LIST_OPERATIONS = "SELECT " + OPERATION_COLUMNS
            + " FROM operation WHERE step = ANY(?) ORDER BY created_at, operation_id LIMIT ?";
    private static final String MARK_OPERATION =
            "UPDATE operation SET step = ?, note = ?, updated_at = ? WHERE operation_id = ?";

    private static final String SELECT_BOARD =
            "SELECT board_date, board_id, revision_id, seed, commission_ids FROM board "
            + "WHERE board_date = ? AND board_id = ?";
    private static final String INSERT_BOARD = """
            INSERT INTO board (board_date, board_id, revision_id, seed, commission_ids) VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (board_date, board_id) DO NOTHING
            """;

    private static final Pattern UUID_PREFIX = Pattern.compile("[0-9a-f-]+");
    private static final Duration COOLDOWN_LOOKBACK = Duration.ofHours(24);
    private static final String RUMOUR_COLUMNS = "id, circuit_id, anchor_key, origin_label, author_uuid, "
            + "author_name_snapshot, anonymous, body, origin_rumour_id, hop_count, status, silenced_by_uuid, "
            + "silenced_at, moderated_by, moderation_reason, moderated_at, created_at, expires_at";
    private static final String RUMOUR_COLUMNS_ALIAS_R = "r.id, r.circuit_id, r.anchor_key, r.origin_label, r.author_uuid, "
            + "r.author_name_snapshot, r.anonymous, r.body, r.origin_rumour_id, r.hop_count, r.status, r.silenced_by_uuid, "
            + "r.silenced_at, r.moderated_by, r.moderation_reason, r.moderated_at, r.created_at, r.expires_at";
    private static final String SELECT_ACTIVE_RUMOURS = "SELECT " + RUMOUR_COLUMNS
            + " FROM rumour WHERE status = 'ACTIVE' AND expires_at > ? ORDER BY created_at DESC, id DESC";
    private static final String SELECT_RUMOUR = "SELECT " + RUMOUR_COLUMNS + " FROM rumour WHERE id = ?";
    private static final String SELECT_RUMOURS_BY_PREFIX = "SELECT " + RUMOUR_COLUMNS
            + " FROM rumour WHERE id::text LIKE ? ORDER BY created_at DESC, id DESC LIMIT ?";
    private static final String INSERT_RUMOUR = """
            INSERT INTO rumour (id, circuit_id, anchor_key, origin_label, author_uuid, author_name_snapshot,
                anonymous, body, origin_rumour_id, hop_count, status, silenced_by_uuid, silenced_at,
                moderated_by, moderation_reason, moderated_at, created_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String SELECT_EXCESS_ACTIVE_RUMOURS = """
            SELECT id FROM rumour
            WHERE circuit_id = ? AND anchor_key = ? AND status = 'ACTIVE' AND expires_at > ?
            ORDER BY created_at DESC, id DESC OFFSET ?
            """;
    private static final String ROTATE_RUMOURS = "UPDATE rumour SET status = 'ROTATED' WHERE id = ANY(?)";
    private static final String SILENCE_RUMOUR = """
            UPDATE rumour SET status = 'SILENCED', silenced_by_uuid = ?, silenced_at = ?
            WHERE id = ? AND status = 'ACTIVE'
            """;
    private static final String SELECT_RUMOUR_ORIGIN = "SELECT id, origin_rumour_id FROM rumour WHERE id = ?";
    private static final String MODERATE_SINGLE_RUMOUR = """
            UPDATE rumour SET status = 'MODERATED', moderated_by = ?, moderation_reason = ?, moderated_at = ?
            WHERE id = ? AND status <> 'MODERATED' RETURNING id
            """;
    private static final String MODERATE_CASCADE_RUMOURS = """
            UPDATE rumour SET status = 'MODERATED', moderated_by = ?, moderation_reason = ?, moderated_at = ?
            WHERE (id = ? OR origin_rumour_id = ?) AND status <> 'MODERATED' RETURNING id
            """;
    private static final String EXPIRE_RUMOURS =
            "UPDATE rumour SET status = 'EXPIRED' WHERE status = 'ACTIVE' AND expires_at <= ?";
    private static final String SELECT_PLAYER_HEARD = """
            SELECT h.rumour_id FROM rumour_heard h
            JOIN rumour r ON r.id = h.rumour_id
            WHERE h.player_uuid = ? AND r.expires_at > ?
            """;
    private static final String SELECT_PLAYER_REMEMBERED = "SELECT " + RUMOUR_COLUMNS_ALIAS_R + ", m.remembered_at "
            + "FROM rumour_memory m JOIN rumour r ON r.id = m.rumour_id "
            + "WHERE m.player_uuid = ? AND r.expires_at > ? AND r.status <> 'MODERATED' "
            + "ORDER BY m.remembered_at DESC, m.rumour_id DESC";
    private static final String SELECT_PLAYER_LAST_POST = """
            SELECT circuit_id, MAX(created_at) FROM rumour
            WHERE author_uuid = ? AND created_at > ?
            GROUP BY circuit_id
            """;
    private static final String INSERT_RUMOUR_HEARD = """
            INSERT INTO rumour_heard (player_uuid, rumour_id, heard_at) VALUES (?, ?, ?)
            ON CONFLICT (player_uuid, rumour_id) DO NOTHING
            """;
    private static final String UPSERT_RUMOUR_MEMORY = """
            INSERT INTO rumour_memory (player_uuid, rumour_id, remembered_at) VALUES (?, ?, ?)
            ON CONFLICT (player_uuid, rumour_id) DO UPDATE SET remembered_at = EXCLUDED.remembered_at
            """;
    private static final String PRUNE_RUMOUR_MEMORY = """
            DELETE FROM rumour_memory
            WHERE player_uuid = ? AND rumour_id IN (
                SELECT rumour_id FROM rumour_memory
                WHERE player_uuid = ?
                ORDER BY remembered_at DESC, rumour_id DESC OFFSET ?)
            """;
    private static final String SELECT_ACTIVE_MUTES = """
            SELECT player_uuid, muted_by, reason, muted_at, expires_at
            FROM rumour_mute WHERE expires_at IS NULL OR expires_at > ?
            """;
    private static final String UPSERT_MUTE = """
            INSERT INTO rumour_mute (player_uuid, muted_by, reason, muted_at, expires_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (player_uuid) DO UPDATE SET
                muted_by = EXCLUDED.muted_by, reason = EXCLUDED.reason,
                muted_at = EXCLUDED.muted_at, expires_at = EXCLUDED.expires_at
            """;
    private static final String DELETE_MUTE = "DELETE FROM rumour_mute WHERE player_uuid = ?";

    private final String schema;
    private final HikariDataSource dataSource;
    private final StorageExecutor executor;

    PostgresStorage(String jdbcUrl, String username, String password, String schema, int poolSize) {
        if (!StorageSupport.isSchemaName(schema)) {
            throw new IllegalArgumentException("Schema name " + schema + " is not a lowercase identifier");
        }
        this.schema = schema;
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(username);
        config.setPassword(password);
        config.setSchema(schema);
        config.setMaximumPoolSize(poolSize);
        config.setPoolName("alina-storage");
        // Driver defaults. The PostgreSQL driver gives a URL parameter of the same name priority over these.
        config.addDataSourceProperty("socketTimeout", String.valueOf(SOCKET_TIMEOUT_SECONDS));
        config.addDataSourceProperty("tcpKeepAlive", "true");
        // Startup parameters of every connection, so the server answers with an error before socketTimeout fires.
        config.addDataSourceProperty("options", "-c lock_timeout=" + LOCK_TIMEOUT_SECONDS + "s -c statement_timeout="
                + STATEMENT_TIMEOUT_SECONDS + "s");
        this.dataSource = new HikariDataSource(config);
        this.executor = new StorageExecutor(poolSize, "alina-storage-", StorageSupport.SHUTDOWN_GRACE);
    }

    /**
     * Applies the migrations the database has not seen yet. Blocks until they finish, so call it when the server
     * starts, never on a tick. A failure stops the server start, because the schema is then not usable.
     */
    void migrate() {
        try {
            PostgresMigrations.apply(dataSource, schema);
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "Alina storage could not migrate schema " + schema + ": " + e.getMessage(), e);
        }
    }

    @Override
    public CompletableFuture<CharacterState> loadCharacter(UUID characterId) {
        return inSnapshot(connection -> {
            int reputation = reputationOf(connection, characterId);
            Map<Identifier, CommissionState> commissions = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_COMMISSIONS)) {
                statement.setObject(1, characterId);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        CommissionState state = commission(rows);
                        commissions.put(state.commissionId(), state);
                    }
                }
            }
            Map<Identifier, AchievementState> achievements = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_ACHIEVEMENTS)) {
                statement.setObject(1, characterId);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        AchievementState state = achievement(rows);
                        achievements.put(state.achievementId(), state);
                    }
                }
            }
            Map<CriterionKey, Integer> criteria = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_CRITERIA)) {
                statement.setObject(1, characterId);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        criteria.put(new CriterionKey(Identifier.parse(rows.getString(1)), rows.getString(2)),
                                rows.getInt(3));
                    }
                }
            }
            return new CharacterState(characterId, reputation, commissions, achievements, criteria);
        });
    }

    @Override
    public CompletableFuture<Void> setReputation(UUID characterId, int reputation, Instant at) {
        OffsetDateTime stamp = utc(StorageSupport.micros(at));
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(UPSERT_REPUTATION)) {
                statement.setObject(1, characterId);
                statement.setInt(2, reputation);
                statement.setObject(3, stamp);
                statement.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> acceptCommission(
            UUID characterId, Identifier commission, long revisionId, Instant acceptedAt) {
        OffsetDateTime accepted = utc(StorageSupport.micros(acceptedAt));
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(ACCEPT_COMMISSION)) {
                statement.setObject(1, characterId);
                statement.setString(2, commission.toString());
                statement.setObject(3, accepted);
                statement.setLong(4, revisionId);
                statement.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Boolean> abandonCommission(UUID characterId, Identifier commission) {
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(DELETE_ACTIVE_COMMISSION)) {
                statement.setObject(1, characterId);
                statement.setString(2, commission.toString());
                return statement.executeUpdate() == 1;
            }
        });
    }

    @Override
    public CompletableFuture<Void> writeCommissionProgress(UUID characterId, Map<Identifier, Integer> progress) {
        Map<Identifier, Integer> ordered = Map.copyOf(progress);
        return inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SET_PROGRESS)) {
                for (Map.Entry<Identifier, Integer> entry : ordered.entrySet()) {
                    StorageSupport.requireNonNegative(entry.getValue(), "progress");
                    statement.setInt(1, entry.getValue());
                    statement.setObject(2, characterId);
                    statement.setString(3, entry.getKey().toString());
                    statement.executeUpdate();
                }
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> clearCommission(UUID characterId, Identifier commission) {
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(DELETE_COMMISSION)) {
                statement.setObject(1, characterId);
                statement.setString(2, commission.toString());
                statement.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> writeAchievement(UUID characterId, AchievementState achievement, Instant at) {
        OffsetDateTime stamp = utc(StorageSupport.micros(at));
        AchievementState stored = StorageSupport.micros(achievement);
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(UPSERT_ACHIEVEMENT)) {
                statement.setObject(1, characterId);
                statement.setString(2, stored.achievementId().toString());
                statement.setInt(3, stored.tier());
                statement.setInt(4, stored.earnCount());
                setOptionalInstant(statement, 5, stored.lastEarnedAt());
                setOptionalInstant(statement, 6, stored.availableAt());
                statement.setObject(7, stamp);
                statement.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> deleteAchievement(UUID characterId, Identifier achievementId) {
        return inTransaction(connection -> {
            deleteCriteriaOf(connection, characterId, achievementId);
            try (PreparedStatement statement = connection.prepareStatement(DELETE_ACHIEVEMENT)) {
                statement.setObject(1, characterId);
                statement.setString(2, achievementId.toString());
                statement.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> writeCriterionProgress(
            UUID characterId, Map<CriterionKey, Integer> counts, Instant at) {
        Map<CriterionKey, Integer> ordered = Map.copyOf(counts);
        OffsetDateTime stamp = utc(StorageSupport.micros(at));
        return inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement(UPSERT_CRITERION);
                    PreparedStatement delete = connection.prepareStatement(DELETE_CRITERION)) {
                for (Map.Entry<CriterionKey, Integer> entry : ordered.entrySet()) {
                    CriterionKey key = entry.getKey();
                    int count = entry.getValue();
                    StorageSupport.requireNoNul(key.criterion(), "criterion");
                    StorageSupport.requireNonNegative(count, "criterion count");
                    if (count == 0) {
                        delete.setObject(1, characterId);
                        delete.setString(2, key.achievementId().toString());
                        delete.setString(3, key.criterion());
                        delete.executeUpdate();
                    } else {
                        upsert.setObject(1, characterId);
                        upsert.setString(2, key.achievementId().toString());
                        upsert.setString(3, key.criterion());
                        upsert.setInt(4, count);
                        upsert.setObject(5, stamp);
                        upsert.executeUpdate();
                    }
                }
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> resetCriterionProgress(UUID characterId, Identifier achievementId) {
        return query(connection -> {
            deleteCriteriaOf(connection, characterId, achievementId);
            return null;
        });
    }

    @Override
    public CompletableFuture<ApplyResult> applyOperation(Operation operation) {
        return inTransaction(connection -> {
            // Normalising can refuse the operation, which rolls back the transaction before anything is written.
            Operation stored = StorageSupport.normalised(operation);
            int inserted;
            try (PreparedStatement insert = connection.prepareStatement(INSERT_OPERATION)) {
                insert.setObject(1, stored.operationId());
                insert.setObject(2, stored.characterId());
                insert.setString(3, StorageSupport.stored(stored.kind()));
                insert.setString(4, stored.subjectId().toString());
                insert.setInt(5, stored.tier());
                insert.setLong(6, stored.revisionId());
                insert.setString(7, stored.worldId());
                insert.setString(8, stored.rewardJson());
                insert.setInt(9, stored.reputationDelta());
                insert.setString(10, OperationEffectCodec.toJson(stored.effect()));
                insert.setString(11, StorageSupport.stored(OperationStep.RECORDED));
                insert.setObject(12, utc(stored.createdAt()));
                insert.setObject(13, utc(stored.createdAt()));
                insert.setNull(14, Types.VARCHAR);
                inserted = insert.executeUpdate();
            }
            // Zero rows: the id was recorded by an earlier, committed transaction, so nothing else applies.
            if (inserted == 0) {
                return new ApplyResult(false, reputationOf(connection, stored.characterId()));
            }
            int reputation = addReputation(connection, stored.characterId(), stored.reputationDelta(),
                    stored.createdAt());
            applyEffect(connection, stored);
            return new ApplyResult(true, reputation);
        });
    }

    @Override
    public CompletableFuture<TradeState> loadTradeState(UUID characterId, LocalDate fromDay) {
        return inSnapshot(connection -> {
            Map<TradeBudgetKey, Integer> budgets = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TRADE_BUDGET)) {
                statement.setObject(1, characterId);
                statement.setObject(2, fromDay);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        budgets.put(new TradeBudgetKey(Identifier.parse(rows.getString(1)),
                                rows.getObject(2, LocalDate.class)), rows.getInt(3));
                    }
                }
            }
            Map<TradePurchaseKey, Integer> purchases = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TRADE_PURCHASES)) {
                statement.setObject(1, characterId);
                statement.setString(2, fromDay.toString());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        purchases.put(new TradePurchaseKey(Identifier.parse(rows.getString(1)), rows.getString(2),
                                rows.getString(3)), rows.getInt(4));
                    }
                }
            }
            return new TradeState(characterId, budgets, purchases);
        });
    }

    @Override
    public CompletableFuture<Void> resetTradeBudget(UUID characterId, Optional<Identifier> shopId, LocalDate tradeDay) {
        return query(connection -> {
            if (shopId.isPresent()) {
                try (PreparedStatement statement = connection.prepareStatement(DELETE_TRADE_BUDGET_OF_SHOP_AND_DAY)) {
                    statement.setObject(1, characterId);
                    statement.setObject(2, tradeDay);
                    statement.setString(3, shopId.get().toString());
                    statement.executeUpdate();
                }
            } else {
                try (PreparedStatement statement = connection.prepareStatement(DELETE_TRADE_BUDGET_OF_DAY)) {
                    statement.setObject(1, characterId);
                    statement.setObject(2, tradeDay);
                    statement.executeUpdate();
                }
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> markOperation(UUID operationId, OperationStep step, Optional<String> note, Instant at) {
        OffsetDateTime stamp = utc(StorageSupport.micros(at));
        return inTransaction(connection -> {
            note.ifPresent(text -> StorageSupport.requireNoNul(text, "note"));
            try (PreparedStatement statement = connection.prepareStatement(MARK_OPERATION)) {
                statement.setString(1, StorageSupport.stored(step));
                setOptionalText(statement, 2, note);
                statement.setObject(3, stamp);
                statement.setObject(4, operationId);
                if (statement.executeUpdate() != 1) {
                    throw new IllegalArgumentException("No operation " + operationId);
                }
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Optional<StoredOperation>> loadOperation(UUID operationId) {
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_OPERATION)) {
                statement.setObject(1, operationId);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(storedOperation(rows));
                }
            }
        });
    }

    @Override
    public CompletableFuture<List<StoredOperation>> listOperations(Set<OperationStep> steps, int limit) {
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        String[] names = steps.stream().map(StorageSupport::stored).toArray(String[]::new);
        return query(connection -> {
            List<StoredOperation> listing = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(LIST_OPERATIONS)) {
                statement.setArray(1, connection.createArrayOf("text", names));
                statement.setInt(2, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        listing.add(storedOperation(rows));
                    }
                }
            }
            return List.copyOf(listing);
        });
    }

    @Override
    public CompletableFuture<Optional<StoredBoard>> loadBoard(LocalDate boardDate, Identifier boardId) {
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_BOARD)) {
                statement.setObject(1, boardDate);
                statement.setString(2, boardId.toString());
                return firstBoard(statement);
            }
        });
    }

    @Override
    public CompletableFuture<StoredBoard> storeBoard(StoredBoard board) {
        return inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(INSERT_BOARD)) {
                insert.setObject(1, board.boardDate());
                insert.setString(2, board.boardId().toString());
                insert.setLong(3, board.revisionId());
                insert.setLong(4, board.seed());
                insert.setArray(5, commissionArray(connection, board.commissionIds()));
                insert.executeUpdate();
            }
            // Inserted now, or inserted earlier by a committed transaction, so the row exists either way.
            try (PreparedStatement select = connection.prepareStatement(SELECT_BOARD)) {
                select.setObject(1, board.boardDate());
                select.setString(2, board.boardId().toString());
                return firstBoard(select).orElseThrow(() -> new SQLException(
                        "Board " + board.boardId() + " for " + board.boardDate() + " is missing after its insert"));
            }
        });
    }

    @Override
    public CompletableFuture<MarketState> loadOrCreateMarket(long seedPoints, long seedAur, LocalDate day, Instant at) {
        if (seedPoints < 1 || seedAur < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "the seed reserves are at least 1, were " + seedPoints + " points and " + seedAur + " Aur"));
        }
        OffsetDateTime stamp = utc(StorageSupport.micros(at));
        return inTransaction(connection -> {
            Optional<MarketState> stored = selectMarket(connection);
            if (stored.isPresent()) {
                return stored.get();
            }
            MarketState seed = new MarketState(seedPoints, seedAur, day);
            try (PreparedStatement insert = connection.prepareStatement(INSERT_MARKET)) {
                insert.setLong(1, seed.points());
                insert.setLong(2, seed.aur());
                insert.setObject(3, seed.restockedDay());
                insert.setObject(4, stamp);
                insert.executeUpdate();
            }
            // Inserted now, or inserted earlier by a committed transaction, so the row exists either way.
            return selectMarket(connection).orElseThrow(() -> new SQLException(
                    "The experience market is missing after its insert"));
        });
    }

    @Override
    public CompletableFuture<Boolean> restockMarket(LocalDate day, long deltaPoints, long deltaAur, Instant at) {
        OffsetDateTime stamp = utc(StorageSupport.micros(at));
        return inTransaction(connection -> {
            // The update takes the row's lock and checks the day under it, so one day's restock applies once.
            try (PreparedStatement restock = connection.prepareStatement(RESTOCK_MARKET)) {
                restock.setLong(1, deltaPoints);
                restock.setLong(2, deltaAur);
                restock.setObject(3, day);
                restock.setObject(4, stamp);
                restock.setObject(5, day);
                return recordedMove(connection, restock, stamp);
            }
        });
    }

    @Override
    public CompletableFuture<Boolean> adjustMarket(long deltaPoints, long deltaAur, Instant at) {
        OffsetDateTime stamp = utc(StorageSupport.micros(at));
        return inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(ADJUST_MARKET)) {
                statement.setLong(1, deltaPoints);
                statement.setLong(2, deltaAur);
                statement.setObject(3, stamp);
                return recordedMove(connection, statement, stamp);
            }
        });
    }

    @Override
    public CompletableFuture<List<MarketTick>> loadMarketTicks(int limit) {
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        return query(connection -> {
            List<MarketTick> ticks = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_MARKET_TICKS)) {
                statement.setInt(1, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        ticks.add(new MarketTick(rows.getLong(1), rows.getLong(2),
                                rows.getObject(3, OffsetDateTime.class).toInstant()));
                    }
                }
            }
            return List.copyOf(ticks);
        });
    }

    @Override
    public CompletableFuture<List<IndexedMarketTick>> loadMarketTicksSince(long afterId, int limit) {
        if (afterId < 0) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("afterId must not be negative, was " + afterId));
        }
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        return query(connection -> {
            List<IndexedMarketTick> ticks = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_MARKET_TICKS_SINCE)) {
                statement.setLong(1, afterId);
                statement.setInt(2, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        ticks.add(new IndexedMarketTick(rows.getLong(1), rows.getLong(2), rows.getLong(3),
                                rows.getObject(4, OffsetDateTime.class).toInstant()));
                    }
                }
            }
            return List.copyOf(ticks);
        });
    }

    @Override
    public CompletableFuture<Optional<MarketState>> loadMarket() {
        return query(PostgresStorage::selectMarket);
    }

    @Override
    public CompletableFuture<TradeSummary> loadTradeSummary(
            LocalDate fromDay, LocalDate toDay, Map<Identifier, Integer> shopBudgets, int topLimit) {
        Objects.requireNonNull(fromDay, "fromDay");
        Objects.requireNonNull(toDay, "toDay");
        Objects.requireNonNull(shopBudgets, "shopBudgets");
        if (fromDay.isAfter(toDay)) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("fromDay " + fromDay + " must not be after toDay " + toDay));
        }
        if (topLimit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("topLimit must be positive, was " + topLimit));
        }
        Map<Identifier, Integer> budgetsCopy = Map.copyOf(shopBudgets);
        return inSnapshot(connection -> {
            List<TradeSummaryAggregator.TradeRow> trades = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TRADE_SUMMARY_OPERATIONS)) {
                statement.setObject(1, fromDay);
                statement.setObject(2, toDay);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        OperationEffect effect = OperationEffectCodec.fromJson(rows.getString(3));
                        if (effect instanceof OperationEffect.TradeSettled trade) {
                            trades.add(new TradeSummaryAggregator.TradeRow(
                                    UUID.fromString(rows.getString(1)), rows.getLong(2), trade));
                        }
                    }
                }
            }
            return TradeSummaryAggregator.aggregate(budgetsCopy, topLimit, trades,
                    selectTradeBudgets(connection, fromDay, toDay), selectTradeHealth(connection));
        });
    }

    @Override
    public CompletableFuture<TradeSummary> loadTradeSummaryBetween(
            Instant since,
            Instant until,
            int bucketMinutes,
            LocalDate fromBudgetDay,
            LocalDate toBudgetDay,
            Map<Identifier, Integer> shopBudgets,
            int topLimit) {
        Objects.requireNonNull(since, "since");
        Objects.requireNonNull(until, "until");
        Objects.requireNonNull(fromBudgetDay, "fromBudgetDay");
        Objects.requireNonNull(toBudgetDay, "toBudgetDay");
        Objects.requireNonNull(shopBudgets, "shopBudgets");
        if (since.isAfter(until)) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("since " + since + " must not be after until " + until));
        }
        if (bucketMinutes < 5 || bucketMinutes > 1440) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("bucketMinutes must be in [5, 1440], was " + bucketMinutes));
        }
        if (fromBudgetDay.isAfter(toBudgetDay)) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException(
                            "fromBudgetDay " + fromBudgetDay + " must not be after toBudgetDay " + toBudgetDay));
        }
        if (topLimit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("topLimit must be positive, was " + topLimit));
        }
        Map<Identifier, Integer> budgetsCopy = Map.copyOf(shopBudgets);
        return inSnapshot(connection -> {
            List<TradeSummaryAggregator.TradeRow> trades = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TRADE_SUMMARY_OPERATIONS_BETWEEN)) {
                statement.setObject(1, utc(since));
                statement.setObject(2, utc(until));
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        OperationEffect effect = OperationEffectCodec.fromJson(rows.getString(4));
                        if (effect instanceof OperationEffect.TradeSettled trade) {
                            trades.add(new TradeSummaryAggregator.TradeRow(
                                    UUID.fromString(rows.getString(1)), rows.getLong(2), instant(rows, 3), trade));
                        }
                    }
                }
            }
            return TradeSummaryAggregator.aggregate(budgetsCopy, topLimit, trades,
                    selectTradeBudgets(connection, fromBudgetDay, toBudgetDay),
                    selectTradeHealth(connection), bucketMinutes);
        });
    }

    private static List<TradeSummaryAggregator.BudgetRow> selectTradeBudgets(
            Connection connection, LocalDate fromDay, LocalDate toDay) throws SQLException {
        List<TradeSummaryAggregator.BudgetRow> budgets = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(SELECT_TRADE_SUMMARY_BUDGETS)) {
            statement.setObject(1, fromDay);
            statement.setObject(2, toDay);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    budgets.add(new TradeSummaryAggregator.BudgetRow(
                            Identifier.parse(rows.getString(1)), rows.getInt(2)));
                }
            }
        }
        return budgets;
    }

    private static TradeSummary.OperationHealth selectTradeHealth(Connection connection) throws SQLException {
        int recordedCount = 0;
        int reconcileCount = 0;
        try (PreparedStatement statement = connection.prepareStatement(SELECT_TRADE_HEALTH);
                ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                String step = rows.getString(1);
                int count = Math.toIntExact(rows.getLong(2));
                if ("recorded".equals(step)) {
                    recordedCount = count;
                } else if ("reconcile".equals(step)) {
                    reconcileCount = count;
                }
            }
        }
        return new TradeSummary.OperationHealth(recordedCount, reconcileCount);
    }

    @Override
    public CompletableFuture<List<StoredOperation>> listRecentTradeOperations(
            Optional<Identifier> shopId,
            Optional<UUID> characterId,
            Set<OperationStep> steps,
            Optional<OperationCursor> before,
            int limit) {
        Objects.requireNonNull(shopId, "shopId");
        Objects.requireNonNull(characterId, "characterId");
        Objects.requireNonNull(steps, "steps");
        Objects.requireNonNull(before, "before");
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        String[] names = steps.stream().map(StorageSupport::stored).toArray(String[]::new);
        Optional<OperationCursor> cursor = before.map(
                c -> new OperationCursor(StorageSupport.micros(c.createdAt()), c.operationId()));
        StringBuilder sql = new StringBuilder("SELECT ").append(OPERATION_COLUMNS)
                .append(" FROM operation WHERE kind = 'trade' AND step = ANY(?)");
        if (shopId.isPresent()) {
            sql.append(" AND subject_id = ?");
        }
        if (characterId.isPresent()) {
            sql.append(" AND character_id = ?");
        }
        if (cursor.isPresent()) {
            sql.append(" AND (created_at < ? OR (created_at = ? AND operation_id < ?))");
        }
        sql.append(" ORDER BY created_at DESC, operation_id DESC LIMIT ?");
        String querySql = sql.toString();
        return query(connection -> {
            List<StoredOperation> listing = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(querySql)) {
                int idx = 1;
                statement.setArray(idx++, connection.createArrayOf("text", names));
                if (shopId.isPresent()) {
                    statement.setString(idx++, shopId.get().toString());
                }
                if (characterId.isPresent()) {
                    statement.setObject(idx++, characterId.get());
                }
                if (cursor.isPresent()) {
                    OffsetDateTime beforeAt = utc(cursor.get().createdAt());
                    statement.setObject(idx++, beforeAt);
                    statement.setObject(idx++, beforeAt);
                    statement.setObject(idx++, cursor.get().operationId());
                }
                statement.setInt(idx, limit);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        listing.add(storedOperation(rows));
                    }
                }
            }
            return List.copyOf(listing);
        });
    }

    @Override
    public void close() {
        executor.close();
        dataSource.close();
    }

    /** A unit of JDBC work. Its result becomes the value of the returned future. */
    private interface Work<T> {
        T apply(Connection connection) throws SQLException;
    }

    /** Runs the work on the executor with a pooled connection in autocommit mode. */
    private <T> CompletableFuture<T> query(Work<T> work) {
        return executor.submit(() -> {
            try (Connection connection = dataSource.getConnection()) {
                return work.apply(connection);
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        });
    }

    /** Runs the work on the executor in one transaction: committed when it returns, rolled back when it throws. */
    private <T> CompletableFuture<T> inTransaction(Work<T> work) {
        return transaction(false, work);
    }

    /** As {@link #inTransaction}, reading one snapshot: the transaction sees the data as of its first statement. */
    private <T> CompletableFuture<T> inSnapshot(Work<T> work) {
        return transaction(true, work);
    }

    private <T> CompletableFuture<T> transaction(boolean snapshot, Work<T> work) {
        return executor.submit(() -> {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    if (snapshot) {
                        try (Statement statement = connection.createStatement()) {
                            statement.execute(SNAPSHOT);
                        }
                    }
                    T result = work.apply(connection);
                    connection.commit();
                    return result;
                } catch (SQLException | RuntimeException e) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackFailure) {
                        e.addSuppressed(rollbackFailure);
                    }
                    throw e;
                }
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        });
    }

    private static int reputationOf(Connection connection, UUID characterId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SELECT_REPUTATION)) {
            statement.setObject(1, characterId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    /** Adds the delta to the character's reputation, creating the row at the delta when there is none. */
    private static int addReputation(Connection connection, UUID characterId, int delta, Instant at)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(ADD_REPUTATION)) {
            statement.setObject(1, characterId);
            statement.setInt(2, delta);
            statement.setObject(3, utc(at));
            try (ResultSet row = statement.executeQuery()) {
                row.next();
                return row.getInt(1);
            }
        }
    }

    private static void applyEffect(Connection connection, Operation operation) throws SQLException {
        switch (operation.effect()) {
            case OperationEffect.CommissionSettled settled -> settle(connection, operation, settled);
            case OperationEffect.AchievementEarned earned -> earn(connection, operation, earned);
            case OperationEffect.TradeSettled trade -> trade(connection, operation, trade);
            case OperationEffect.RumourFeeSettled ignored -> {}
        }
    }

    /**
     * A trade. The shop's budget for the day goes up by the Aur paid, unless none was paid, and each purchase's count
     * goes up under its offer and period. The experience market's reserves move by the trade's deltas exactly, when a delta
     * is not 0. An integer that would overflow fails the statement, so the transaction rolls back.
     */
    private static void trade(Connection connection, Operation operation, OperationEffect.TradeSettled trade)
            throws SQLException {
        OffsetDateTime at = utc(operation.createdAt());
        if (trade.aurPaid() > 0) {
            try (PreparedStatement statement = connection.prepareStatement(ADD_TRADE_BUDGET)) {
                statement.setObject(1, operation.characterId());
                statement.setString(2, trade.shopId().toString());
                statement.setObject(3, trade.tradeDay());
                statement.setInt(4, trade.aurPaid());
                statement.setObject(5, at);
                statement.executeUpdate();
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(ADD_TRADE_PURCHASE)) {
            for (OperationEffect.TradeSettled.Purchase purchase : trade.purchases()) {
                statement.setObject(1, operation.characterId());
                statement.setString(2, trade.shopId().toString());
                statement.setString(3, purchase.offerId());
                statement.setString(4, purchase.period());
                statement.setInt(5, purchase.count());
                statement.setObject(6, at);
                statement.executeUpdate();
            }
        }
        if (trade.marketPoints() != 0 || trade.marketAur() != 0) {
            addMarketReserves(connection, at, trade.marketPoints(), trade.marketAur());
        }
    }

    /**
     * Adds a trade's change to the market's reserves exactly, and records a tick of them. No row matches without a market, so
     * the change is dropped and no tick is recorded.
     */
    private static void addMarketReserves(Connection connection, OffsetDateTime at, long points, long aur)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(ADD_MARKET_RESERVES)) {
            statement.setLong(1, points);
            statement.setLong(2, aur);
            statement.setObject(3, at);
            recordedMove(connection, statement, at);
        }
    }

    /**
     * Runs a statement that changes the market row and returns its reserves after the change. Each such change records a tick
     * of those reserves, then prunes the ticks older than the newest {@link StorageSupport#MARKET_TICKS_KEPT}. Returns false,
     * and records nothing, when no row matched.
     */
    private static boolean recordedMove(Connection connection, PreparedStatement statement, OffsetDateTime at)
            throws SQLException {
        try (ResultSet row = statement.executeQuery()) {
            if (!row.next()) {
                return false;
            }
            try (PreparedStatement insert = connection.prepareStatement(INSERT_MARKET_TICK)) {
                insert.setLong(1, row.getLong(1));
                insert.setLong(2, row.getLong(2));
                insert.setObject(3, at);
                insert.executeUpdate();
            }
        }
        try (PreparedStatement prune = connection.prepareStatement(PRUNE_MARKET_TICKS)) {
            prune.setInt(1, StorageSupport.MARKET_TICKS_KEPT);
            prune.executeUpdate();
        }
        return true;
    }

    private static Optional<MarketState> selectMarket(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SELECT_MARKET);
                ResultSet row = statement.executeQuery()) {
            if (!row.next()) {
                return Optional.empty();
            }
            return Optional.of(new MarketState(row.getLong(1), row.getLong(2), row.getObject(3, LocalDate.class)));
        }
    }

    /** A turn-in. A row that exists keeps its accepted time and revision, and a new row takes the operation's. */
    private static void settle(Connection connection, Operation operation, OperationEffect.CommissionSettled settled)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SETTLE_COMMISSION)) {
            OffsetDateTime at = utc(operation.createdAt());
            statement.setObject(1, operation.characterId());
            statement.setString(2, settled.commissionId().toString());
            statement.setString(3, StorageSupport.stored(settled.status()));
            statement.setObject(4, at);
            statement.setObject(5, at);
            setOptionalInstant(statement, 6, settled.cooldownUntil());
            statement.setLong(7, operation.revisionId());
            statement.executeUpdate();
        }
    }

    /**
     * An earn. The tier keeps the highest, the count goes up by one, and the availability is the earn's unless the stored tier
     * is above the earn's, when the stored availability stays.
     */
    private static void earn(Connection connection, Operation operation, OperationEffect.AchievementEarned earned)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(EARN_ACHIEVEMENT)) {
            OffsetDateTime at = utc(operation.createdAt());
            statement.setObject(1, operation.characterId());
            statement.setString(2, earned.achievementId().toString());
            statement.setInt(3, earned.tier());
            statement.setObject(4, at);
            setOptionalInstant(statement, 5, earned.availableAt());
            statement.setObject(6, at);
            statement.executeUpdate();
        }
    }

    private static void deleteCriteriaOf(Connection connection, UUID characterId, Identifier achievementId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DELETE_CRITERIA_OF_ACHIEVEMENT)) {
            statement.setObject(1, characterId);
            statement.setString(2, achievementId.toString());
            statement.executeUpdate();
        }
    }

    private static Array commissionArray(Connection connection, List<Identifier> ids) throws SQLException {
        return connection.createArrayOf("text", ids.stream().map(Identifier::toString).toArray(String[]::new));
    }

    private static Optional<StoredBoard> firstBoard(PreparedStatement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery()) {
            if (!rows.next()) {
                return Optional.empty();
            }
            String[] ids = (String[]) rows.getArray(5).getArray();
            return Optional.of(new StoredBoard(
                    rows.getObject(1, LocalDate.class),
                    Identifier.parse(rows.getString(2)),
                    rows.getLong(3),
                    rows.getLong(4),
                    Arrays.stream(ids).map(Identifier::parse).toList()));
        }
    }

    private static StoredOperation storedOperation(ResultSet row) throws SQLException {
        Operation operation = new Operation(
                UUID.fromString(row.getString(1)),
                UUID.fromString(row.getString(2)),
                StorageSupport.fromStored(OperationKind.class, row.getString(3)),
                Identifier.parse(row.getString(4)),
                row.getInt(5),
                row.getLong(6),
                row.getString(7),
                CanonicalJson.of(row.getString(8)),
                row.getInt(9),
                OperationEffectCodec.fromJson(row.getString(10)),
                instant(row, 12));
        return new StoredOperation(
                operation,
                StorageSupport.fromStored(OperationStep.class, row.getString(11)),
                instant(row, 13),
                Optional.ofNullable(row.getString(14)));
    }

    private static CommissionState commission(ResultSet row) throws SQLException {
        return new CommissionState(
                Identifier.parse(row.getString(1)),
                StorageSupport.fromStored(CommissionStatus.class, row.getString(2)),
                row.getInt(3),
                instant(row, 4),
                optionalInstant(row, 5),
                optionalInstant(row, 6),
                row.getLong(7));
    }

    private static AchievementState achievement(ResultSet row) throws SQLException {
        return new AchievementState(
                Identifier.parse(row.getString(1)),
                row.getInt(2),
                row.getInt(3),
                optionalInstant(row, 4),
                optionalInstant(row, 5));
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, int column) throws SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }

    private static Optional<Instant> optionalInstant(ResultSet row, int column) throws SQLException {
        return Optional.ofNullable(row.getObject(column, OffsetDateTime.class)).map(OffsetDateTime::toInstant);
    }

    private static void setOptionalInstant(PreparedStatement statement, int index, Optional<Instant> value)
            throws SQLException {
        if (value.isPresent()) {
            statement.setObject(index, utc(value.get()));
        } else {
            statement.setNull(index, Types.TIMESTAMP_WITH_TIMEZONE);
        }
    }

    private static void setOptionalText(PreparedStatement statement, int index, Optional<String> value)
            throws SQLException {
        if (value.isPresent()) {
            statement.setString(index, value.get());
        } else {
            statement.setNull(index, Types.VARCHAR);
        }
    }

    // RumourStorage

    @Override
    public CompletableFuture<List<StoredRumour>> loadActiveRumours(Instant now) {
        OffsetDateTime at = utc(StorageSupport.micros(Objects.requireNonNull(now, "now")));
        return query(connection -> {
            List<StoredRumour> rows = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_ACTIVE_RUMOURS)) {
                statement.setObject(1, at);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        rows.add(storedRumour(rs));
                    }
                }
            }
            return List.copyOf(rows);
        });
    }

    @Override
    public CompletableFuture<List<StoredRumour>> listRumours(
            Optional<Identifier> circuitId, Optional<RumourStatus> status, Instant now, int limit) {
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        Instant atInstant = StorageSupport.micros(Objects.requireNonNull(now, "now"));
        OffsetDateTime at = utc(atInstant);
        return query(connection -> {
            StringBuilder sql = new StringBuilder("SELECT ").append(RUMOUR_COLUMNS).append(" FROM rumour WHERE 1=1");
            if (circuitId.isPresent()) {
                sql.append(" AND circuit_id = ?");
            }
            if (status.isPresent()) {
                switch (status.get()) {
                    case ACTIVE -> sql.append(" AND status = 'ACTIVE' AND expires_at > ?");
                    case EXPIRED -> sql.append(" AND (status = 'EXPIRED' OR (status = 'ACTIVE' AND expires_at <= ?))");
                    case ROTATED, SILENCED, MODERATED -> sql.append(" AND status = ?");
                }
            }
            sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
            List<StoredRumour> rows = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                int idx = 1;
                if (circuitId.isPresent()) {
                    statement.setString(idx++, circuitId.get().toString());
                }
                if (status.isPresent()) {
                    switch (status.get()) {
                        case ACTIVE, EXPIRED -> statement.setObject(idx++, at);
                        case ROTATED, SILENCED, MODERATED -> statement.setString(idx++, status.get().name());
                    }
                }
                statement.setInt(idx, limit);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        StoredRumour row = storedRumour(rs);
                        RumourStatus eff = row.effectiveStatusAt(atInstant);
                        rows.add(eff == row.status() ? row : row.withStatus(eff));
                    }
                }
            }
            return List.copyOf(rows);
        });
    }

    @Override
    public CompletableFuture<Optional<StoredRumour>> loadRumour(UUID rumourId) {
        Objects.requireNonNull(rumourId, "rumourId");
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_RUMOUR)) {
                statement.setObject(1, rumourId);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(storedRumour(rs)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public CompletableFuture<List<StoredRumour>> findRumoursByIdPrefix(String prefix, int limit) {
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        String lower = Objects.requireNonNull(prefix, "prefix").trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || !UUID_PREFIX.matcher(lower).matches()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return query(connection -> {
            List<StoredRumour> rows = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_RUMOURS_BY_PREFIX)) {
                statement.setString(1, lower + "%");
                statement.setInt(2, limit);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        rows.add(storedRumour(rs));
                    }
                }
            }
            return List.copyOf(rows);
        });
    }

    @Override
    public CompletableFuture<List<UUID>> insertRumourAndRotate(StoredRumour rumour, int maxActivePerBoard, Instant now) {
        if (maxActivePerBoard < 1) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("maxActivePerBoard must be at least 1, was " + maxActivePerBoard));
        }
        OffsetDateTime at = utc(StorageSupport.micros(Objects.requireNonNull(now, "now")));
        return inTransaction(connection -> {
            StoredRumour stored = StorageSupport.normalised(rumour);
            try (PreparedStatement insert = connection.prepareStatement(INSERT_RUMOUR)) {
                insert.setObject(1, stored.id());
                insert.setString(2, stored.circuitId().toString());
                insert.setString(3, stored.anchorKey());
                insert.setString(4, stored.originLabel());
                insert.setObject(5, stored.authorUuid());
                insert.setString(6, stored.authorNameSnapshot());
                insert.setBoolean(7, stored.anonymous());
                insert.setString(8, stored.body());
                setOptionalUuid(insert, 9, stored.originRumourId());
                insert.setInt(10, stored.hopCount());
                insert.setString(11, stored.status().name());
                setOptionalUuid(insert, 12, stored.silencedByUuid());
                setOptionalInstant(insert, 13, stored.silencedAt());
                setOptionalText(insert, 14, stored.moderatedBy());
                setOptionalText(insert, 15, stored.moderationReason());
                setOptionalInstant(insert, 16, stored.moderatedAt());
                insert.setObject(17, utc(stored.createdAt()));
                insert.setObject(18, utc(stored.expiresAt()));
                insert.executeUpdate();
            }
            List<UUID> excess = new ArrayList<>();
            try (PreparedStatement select = connection.prepareStatement(SELECT_EXCESS_ACTIVE_RUMOURS)) {
                select.setString(1, stored.circuitId().toString());
                select.setString(2, stored.anchorKey());
                select.setObject(3, at);
                select.setInt(4, maxActivePerBoard);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        excess.add(rs.getObject(1, UUID.class));
                    }
                }
            }
            if (!excess.isEmpty()) {
                try (PreparedStatement rotate = connection.prepareStatement(ROTATE_RUMOURS)) {
                    rotate.setArray(1, connection.createArrayOf("uuid", excess.toArray()));
                    rotate.executeUpdate();
                }
            }
            return List.copyOf(excess);
        });
    }

    @Override
    public CompletableFuture<Boolean> silenceRumour(UUID rumourId, UUID silencedByUuid, Instant silencedAt) {
        Objects.requireNonNull(rumourId, "rumourId");
        Objects.requireNonNull(silencedByUuid, "silencedByUuid");
        OffsetDateTime at = utc(StorageSupport.micros(Objects.requireNonNull(silencedAt, "silencedAt")));
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SILENCE_RUMOUR)) {
                statement.setObject(1, silencedByUuid);
                statement.setObject(2, at);
                statement.setObject(3, rumourId);
                return statement.executeUpdate() == 1;
            }
        });
    }

    @Override
    public CompletableFuture<List<UUID>> moderateRumour(
            UUID rumourId, boolean cascade, String moderatedBy, Optional<String> reason, Instant moderatedAt) {
        Objects.requireNonNull(rumourId, "rumourId");
        Objects.requireNonNull(moderatedBy, "moderatedBy");
        Objects.requireNonNull(reason, "reason");
        OffsetDateTime at = utc(StorageSupport.micros(Objects.requireNonNull(moderatedAt, "moderatedAt")));
        return inTransaction(connection -> {
            StorageSupport.requireNoNul(moderatedBy, "moderatedBy");
            reason.ifPresent(text -> StorageSupport.requireNoNul(text, "reason"));
            UUID rootId = null;
            try (PreparedStatement select = connection.prepareStatement(SELECT_RUMOUR_ORIGIN)) {
                select.setObject(1, rumourId);
                try (ResultSet rs = select.executeQuery()) {
                    if (!rs.next()) {
                        return List.of();
                    }
                    UUID id = rs.getObject(1, UUID.class);
                    UUID origin = rs.getObject(2, UUID.class);
                    rootId = origin != null ? origin : id;
                }
            }
            List<UUID> updated = new ArrayList<>();
            if (!cascade) {
                try (PreparedStatement update = connection.prepareStatement(MODERATE_SINGLE_RUMOUR)) {
                    update.setString(1, moderatedBy);
                    setOptionalText(update, 2, reason);
                    update.setObject(3, at);
                    update.setObject(4, rumourId);
                    try (ResultSet rs = update.executeQuery()) {
                        while (rs.next()) {
                            updated.add(rs.getObject(1, UUID.class));
                        }
                    }
                }
            } else {
                try (PreparedStatement update = connection.prepareStatement(MODERATE_CASCADE_RUMOURS)) {
                    update.setString(1, moderatedBy);
                    setOptionalText(update, 2, reason);
                    update.setObject(3, at);
                    update.setObject(4, rootId);
                    update.setObject(5, rootId);
                    try (ResultSet rs = update.executeQuery()) {
                        while (rs.next()) {
                            updated.add(rs.getObject(1, UUID.class));
                        }
                    }
                }
            }
            return List.copyOf(updated);
        });
    }

    @Override
    public CompletableFuture<Integer> expireRumours(Instant now) {
        OffsetDateTime at = utc(StorageSupport.micros(Objects.requireNonNull(now, "now")));
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(EXPIRE_RUMOURS)) {
                statement.setObject(1, at);
                return statement.executeUpdate();
            }
        });
    }

    @Override
    public CompletableFuture<PlayerRumourState> loadPlayerRumourState(UUID playerUuid, Instant now) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Instant atInstant = StorageSupport.micros(Objects.requireNonNull(now, "now"));
        OffsetDateTime at = utc(atInstant);
        OffsetDateTime cutoff = utc(atInstant.minus(COOLDOWN_LOOKBACK));
        return inSnapshot(connection -> {
            Set<UUID> heard = new HashSet<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_PLAYER_HEARD)) {
                statement.setObject(1, playerUuid);
                statement.setObject(2, at);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        heard.add(rs.getObject(1, UUID.class));
                    }
                }
            }
            List<RememberedRumour> remembered = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_PLAYER_REMEMBERED)) {
                statement.setObject(1, playerUuid);
                statement.setObject(2, at);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        remembered.add(new RememberedRumour(storedRumour(rs), instant(rs, 19)));
                    }
                }
            }
            Map<Identifier, Instant> lastPost = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_PLAYER_LAST_POST)) {
                statement.setObject(1, playerUuid);
                statement.setObject(2, cutoff);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        lastPost.put(Identifier.parse(rs.getString(1)), instant(rs, 2));
                    }
                }
            }
            return new PlayerRumourState(playerUuid, heard, remembered, lastPost);
        });
    }

    @Override
    public CompletableFuture<Void> markRumourHeard(UUID playerUuid, UUID rumourId, Instant heardAt) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(rumourId, "rumourId");
        OffsetDateTime at = utc(StorageSupport.micros(Objects.requireNonNull(heardAt, "heardAt")));
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(INSERT_RUMOUR_HEARD)) {
                statement.setObject(1, playerUuid);
                statement.setObject(2, rumourId);
                statement.setObject(3, at);
                statement.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> rememberRumour(UUID playerUuid, UUID rumourId, Instant rememberedAt, int maxRemembered) {
        if (maxRemembered < 1) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("maxRemembered must be at least 1, was " + maxRemembered));
        }
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(rumourId, "rumourId");
        OffsetDateTime at = utc(StorageSupport.micros(Objects.requireNonNull(rememberedAt, "rememberedAt")));
        return inTransaction(connection -> {
            try (PreparedStatement upsert = connection.prepareStatement(UPSERT_RUMOUR_MEMORY)) {
                upsert.setObject(1, playerUuid);
                upsert.setObject(2, rumourId);
                upsert.setObject(3, at);
                upsert.executeUpdate();
            }
            try (PreparedStatement prune = connection.prepareStatement(PRUNE_RUMOUR_MEMORY)) {
                prune.setObject(1, playerUuid);
                prune.setObject(2, playerUuid);
                prune.setInt(3, maxRemembered);
                prune.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Map<UUID, RumourMute>> loadActiveMutes(Instant now) {
        OffsetDateTime at = utc(StorageSupport.micros(Objects.requireNonNull(now, "now")));
        return query(connection -> {
            Map<UUID, RumourMute> mutes = new HashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(SELECT_ACTIVE_MUTES)) {
                statement.setObject(1, at);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        RumourMute mute = new RumourMute(
                                rs.getObject(1, UUID.class),
                                rs.getString(2),
                                Optional.ofNullable(rs.getString(3)),
                                instant(rs, 4),
                                optionalInstant(rs, 5));
                        mutes.put(mute.playerUuid(), mute);
                    }
                }
            }
            return Map.copyOf(mutes);
        });
    }

    @Override
    public CompletableFuture<Void> upsertMute(RumourMute mute) {
        Objects.requireNonNull(mute, "mute");
        return query(connection -> {
            RumourMute stored = StorageSupport.normalised(mute);
            try (PreparedStatement statement = connection.prepareStatement(UPSERT_MUTE)) {
                statement.setObject(1, stored.playerUuid());
                statement.setString(2, stored.mutedBy());
                setOptionalText(statement, 3, stored.reason());
                statement.setObject(4, utc(stored.mutedAt()));
                setOptionalInstant(statement, 5, stored.expiresAt());
                statement.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Boolean> deleteMute(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(DELETE_MUTE)) {
                statement.setObject(1, playerUuid);
                return statement.executeUpdate() == 1;
            }
        });
    }

    private static StoredRumour storedRumour(ResultSet rs) throws SQLException {
        return new StoredRumour(
                rs.getObject(1, UUID.class),
                Identifier.parse(rs.getString(2)),
                rs.getString(3),
                rs.getString(4),
                rs.getObject(5, UUID.class),
                rs.getString(6),
                rs.getBoolean(7),
                rs.getString(8),
                Optional.ofNullable(rs.getObject(9, UUID.class)),
                rs.getInt(10),
                RumourStatus.valueOf(rs.getString(11)),
                Optional.ofNullable(rs.getObject(12, UUID.class)),
                optionalInstant(rs, 13),
                Optional.ofNullable(rs.getString(14)),
                Optional.ofNullable(rs.getString(15)),
                optionalInstant(rs, 16),
                instant(rs, 17),
                instant(rs, 18));
    }

    private static void setOptionalUuid(PreparedStatement statement, int index, Optional<UUID> value)
            throws SQLException {
        if (value.isPresent()) {
            statement.setObject(index, value.get());
        } else {
            statement.setNull(index, Types.OTHER);
        }
    }
}
