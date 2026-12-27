package town.lampas.alina.storage;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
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
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;

/**
 * Keeps all state in memory. It is the backend when no database is configured, and the one the contract tests run
 * against. Each call runs on a small executor and completes its future there, as the PostgreSQL backend does. One lock
 * guards the state, so calls from any thread see it consistently, and each call applies its changes all or none.
 * Closing the instance discards everything. The server's storage comes from {@link StorageModule}; GameTests build
 * their own instance so that they do not share state with it.
 */
public final class InMemoryStorage implements AlinaStorage {
    private static final int THREADS = 2;
    /** The order PostgreSQL gives {@code created_at, operation_id}: a UUID's text sorts as its bytes do. */
    private static final Comparator<StoredOperation> OLDEST_FIRST = Comparator
            .comparing((StoredOperation stored) -> stored.operation().createdAt())
            .thenComparing(stored -> stored.operation().operationId().toString());
    /** Descending order matching PostgreSQL {@code ORDER BY created_at DESC, operation_id DESC}. */
    private static final Comparator<StoredOperation> NEWEST_FIRST = Comparator
            .comparing((StoredOperation stored) -> stored.operation().createdAt()).reversed()
            .thenComparing(stored -> stored.operation().operationId().toString(), Comparator.reverseOrder());
    private static final Comparator<StoredRumour> RUMOUR_NEWEST_FIRST = Comparator
            .comparing(StoredRumour::createdAt).reversed()
            .thenComparing(rumour -> rumour.id().toString(), Comparator.reverseOrder());
    private static final Pattern UUID_PREFIX = Pattern.compile("[0-9a-f-]+");
    private static final Duration COOLDOWN_LOOKBACK = Duration.ofHours(24);

    /** A board's key: one board per date and board id. */
    private record BoardKey(LocalDate date, Identifier boardId) {}

    private final Object lock = new Object();
    private final StorageExecutor executor =
            new StorageExecutor(THREADS, "alina-memory-storage-", StorageSupport.SHUTDOWN_GRACE);
    private final Map<UUID, Integer> reputation = new HashMap<>();
    private final Map<UUID, Map<Identifier, CommissionState>> commissions = new HashMap<>();
    private final Map<UUID, Map<Identifier, AchievementState>> achievements = new HashMap<>();
    private final Map<UUID, Map<CriterionKey, Integer>> criteria = new HashMap<>();
    private final Map<UUID, StoredOperation> operations = new HashMap<>();
    private final Map<BoardKey, StoredBoard> boards = new HashMap<>();
    private final Map<UUID, Map<TradeBudgetKey, Integer>> tradeBudgets = new HashMap<>();
    private final Map<UUID, Map<TradePurchaseKey, Integer>> tradePurchases = new HashMap<>();
    /** The experience market's row, or null until it is created. */
    private MarketState market;
    /** The newest market ticks, oldest first, at most {@link StorageSupport#MARKET_TICKS_KEPT}. */
    private final List<IndexedMarketTick> marketTicks = new ArrayList<>();
    private long nextMarketTickId = 1;
    private final Map<UUID, StoredRumour> rumours = new HashMap<>();
    private final Map<UUID, Map<UUID, Instant>> rumoursHeard = new HashMap<>();
    private final Map<UUID, Map<UUID, Instant>> rumoursRemembered = new HashMap<>();
    private final Map<UUID, RumourMute> rumourMutes = new HashMap<>();

    @Override
    public CompletableFuture<CharacterState> loadCharacter(UUID characterId) {
        return locked(() -> new CharacterState(
                characterId,
                reputation.getOrDefault(characterId, 0),
                commissions.getOrDefault(characterId, Map.of()),
                achievements.getOrDefault(characterId, Map.of()),
                criteria.getOrDefault(characterId, Map.of())));
    }

    @Override
    public CompletableFuture<Void> setReputation(UUID characterId, int value, Instant at) {
        return locked(() -> {
            reputation.put(characterId, value);
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> acceptCommission(
            UUID characterId, Identifier commission, long revisionId, Instant acceptedAt) {
        Instant accepted = StorageSupport.micros(acceptedAt);
        return locked(() -> {
            commissionsOf(characterId).put(commission, new CommissionState(
                    commission, CommissionStatus.ACTIVE, 0, accepted, Optional.empty(), Optional.empty(), revisionId));
            return null;
        });
    }

    @Override
    public CompletableFuture<Boolean> abandonCommission(UUID characterId, Identifier commission) {
        return locked(() -> {
            Map<Identifier, CommissionState> byId = commissions.get(characterId);
            CommissionState row = byId == null ? null : byId.get(commission);
            if (row == null || row.status() != CommissionStatus.ACTIVE) {
                return false;
            }
            byId.remove(commission);
            return true;
        });
    }

    @Override
    public CompletableFuture<Void> writeCommissionProgress(UUID characterId, Map<Identifier, Integer> progress) {
        Map<Identifier, Integer> ordered = Map.copyOf(progress);
        return locked(() -> {
            for (Integer value : ordered.values()) {
                StorageSupport.requireNonNegative(value, "progress");
            }
            Map<Identifier, CommissionState> byId = commissions.get(characterId);
            if (byId == null) {
                return null;
            }
            for (Map.Entry<Identifier, Integer> entry : ordered.entrySet()) {
                CommissionState row = byId.get(entry.getKey());
                if (row != null && row.status() == CommissionStatus.ACTIVE) {
                    byId.put(entry.getKey(), new CommissionState(row.commissionId(), row.status(), entry.getValue(),
                            row.acceptedAt(), row.completedAt(), row.cooldownUntil(), row.revisionId()));
                }
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> clearCommission(UUID characterId, Identifier commission) {
        return locked(() -> {
            Map<Identifier, CommissionState> byId = commissions.get(characterId);
            if (byId != null) {
                byId.remove(commission);
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> writeAchievement(UUID characterId, AchievementState achievement, Instant at) {
        AchievementState stored = StorageSupport.micros(achievement);
        return locked(() -> {
            achievementsOf(characterId).put(stored.achievementId(), stored);
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> deleteAchievement(UUID characterId, Identifier achievementId) {
        return locked(() -> {
            Map<Identifier, AchievementState> byId = achievements.get(characterId);
            if (byId != null) {
                byId.remove(achievementId);
            }
            removeCriteria(characterId, achievementId);
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> writeCriterionProgress(
            UUID characterId, Map<CriterionKey, Integer> counts, Instant at) {
        Map<CriterionKey, Integer> ordered = Map.copyOf(counts);
        return locked(() -> {
            for (Map.Entry<CriterionKey, Integer> entry : ordered.entrySet()) {
                StorageSupport.requireNoNul(entry.getKey().criterion(), "criterion");
                StorageSupport.requireNonNegative(entry.getValue(), "criterion count");
            }
            Map<CriterionKey, Integer> rows = criteriaOf(characterId);
            for (Map.Entry<CriterionKey, Integer> entry : ordered.entrySet()) {
                if (entry.getValue() == 0) {
                    rows.remove(entry.getKey());
                } else {
                    rows.put(entry.getKey(), entry.getValue());
                }
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> resetCriterionProgress(UUID characterId, Identifier achievementId) {
        return locked(() -> {
            removeCriteria(characterId, achievementId);
            return null;
        });
    }

    @Override
    public CompletableFuture<ApplyResult> applyOperation(Operation operation) {
        return locked(() -> {
            // Normalising can refuse the operation, before anything is changed.
            Operation stored = StorageSupport.normalised(operation);
            UUID character = stored.characterId();
            if (operations.containsKey(stored.operationId())) {
                return new ApplyResult(false, reputation.getOrDefault(character, 0));
            }
            // Every value that can fail is computed before the first put, so a failure leaves the state as it was.
            int next = Math.addExact(reputation.getOrDefault(character, 0), stored.reputationDelta());
            Runnable change = switch (stored.effect()) {
                case OperationEffect.CommissionSettled settled -> {
                    CommissionState row = settledRow(stored, settled);
                    yield () -> commissionsOf(character).put(row.commissionId(), row);
                }
                case OperationEffect.AchievementEarned earned -> {
                    AchievementState row = earnedRow(stored, earned);
                    yield () -> achievementsOf(character).put(row.achievementId(), row);
                }
                case OperationEffect.TradeSettled trade -> {
                    Map<TradeBudgetKey, Integer> budgets = budgetsAfter(character, trade);
                    Map<TradePurchaseKey, Integer> purchases = purchasesAfter(character, trade);
                    Optional<MarketState> reserves = marketAfter(trade);
                    yield () -> {
                        tradeBudgetsOf(character).putAll(budgets);
                        tradePurchasesOf(character).putAll(purchases);
                        reserves.ifPresent(moved -> {
                            market = moved;
                            recordTick(moved, stored.createdAt());
                        });
                    };
                }
                case OperationEffect.RumourFeeSettled ignored -> () -> {};
            };
            operations.put(stored.operationId(),
                    new StoredOperation(stored, OperationStep.RECORDED, stored.createdAt(), Optional.empty()));
            reputation.put(character, next);
            change.run();
            return new ApplyResult(true, next);
        });
    }

    @Override
    public CompletableFuture<TradeState> loadTradeState(UUID characterId, LocalDate fromDay) {
        return locked(() -> {
            Map<TradeBudgetKey, Integer> budgets = new HashMap<>();
            for (Map.Entry<TradeBudgetKey, Integer> entry : tradeBudgets.getOrDefault(characterId, Map.of()).entrySet()) {
                if (!entry.getKey().tradeDay().isBefore(fromDay)) {
                    budgets.put(entry.getKey(), entry.getValue());
                }
            }
            Map<TradePurchaseKey, Integer> purchases = new HashMap<>();
            for (Map.Entry<TradePurchaseKey, Integer> entry
                    : tradePurchases.getOrDefault(characterId, Map.of()).entrySet()) {
                if (purchaseCounts(entry.getKey().period(), fromDay)) {
                    purchases.put(entry.getKey(), entry.getValue());
                }
            }
            return new TradeState(characterId, budgets, purchases);
        });
    }

    @Override
    public CompletableFuture<Void> resetTradeBudget(UUID characterId, Optional<Identifier> shopId, LocalDate tradeDay) {
        return locked(() -> {
            Map<TradeBudgetKey, Integer> budgets = tradeBudgets.get(characterId);
            if (budgets != null) {
                budgets.keySet().removeIf(key -> key.tradeDay().equals(tradeDay)
                        && (shopId.isEmpty() || shopId.get().equals(key.shopId())));
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> markOperation(UUID operationId, OperationStep step, Optional<String> note, Instant at) {
        Instant stamp = StorageSupport.micros(at);
        return locked(() -> {
            note.ifPresent(text -> StorageSupport.requireNoNul(text, "note"));
            StoredOperation existing = operations.get(operationId);
            if (existing == null) {
                throw new IllegalArgumentException("No operation " + operationId);
            }
            operations.put(operationId, new StoredOperation(existing.operation(), step, stamp, note));
            return null;
        });
    }

    @Override
    public CompletableFuture<Optional<StoredOperation>> loadOperation(UUID operationId) {
        return locked(() -> Optional.ofNullable(operations.get(operationId)));
    }

    @Override
    public CompletableFuture<List<StoredOperation>> listOperations(Set<OperationStep> steps, int limit) {
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        Set<OperationStep> wanted = Set.copyOf(steps);
        return locked(() -> operations.values().stream()
                .filter(stored -> wanted.contains(stored.step()))
                .sorted(OLDEST_FIRST)
                .limit(limit)
                .toList());
    }

    @Override
    public CompletableFuture<Optional<StoredBoard>> loadBoard(LocalDate boardDate, Identifier boardId) {
        return locked(() -> Optional.ofNullable(boards.get(new BoardKey(boardDate, boardId))));
    }

    @Override
    public CompletableFuture<StoredBoard> storeBoard(StoredBoard board) {
        return locked(() -> boards.computeIfAbsent(new BoardKey(board.boardDate(), board.boardId()), key -> board));
    }

    @Override
    public CompletableFuture<MarketState> loadOrCreateMarket(long seedPoints, long seedAur, LocalDate day, Instant at) {
        if (seedPoints < 1 || seedAur < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(
                    "the seed reserves are at least 1, were " + seedPoints + " points and " + seedAur + " Aur"));
        }
        return locked(() -> {
            if (market == null) {
                market = new MarketState(seedPoints, seedAur, day);
            }
            return market;
        });
    }

    @Override
    public CompletableFuture<Boolean> restockMarket(LocalDate day, long deltaPoints, long deltaAur, Instant at) {
        return locked(() -> {
            if (market == null || !market.restockedDay().isBefore(day)) {
                return false;
            }
            // Every value that can fail is computed before the first change. The live reserves are the exact sum.
            MarketState restocked = new MarketState(
                    Math.addExact(market.points(), deltaPoints),
                    Math.addExact(market.aur(), deltaAur),
                    day);
            market = restocked;
            recordTick(restocked, at);
            return true;
        });
    }

    @Override
    public CompletableFuture<Boolean> adjustMarket(long deltaPoints, long deltaAur, Instant at) {
        return locked(() -> {
            if (market == null) {
                return false;
            }
            MarketState adjusted = new MarketState(Math.addExact(market.points(), deltaPoints),
                    Math.addExact(market.aur(), deltaAur), market.restockedDay());
            market = adjusted;
            recordTick(adjusted, at);
            return true;
        });
    }

    @Override
    public CompletableFuture<List<MarketTick>> loadMarketTicks(int limit) {
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        return locked(() -> {
            List<MarketTick> newest = new ArrayList<>();
            for (int index = marketTicks.size() - 1; index >= 0 && newest.size() < limit; index--) {
                IndexedMarketTick tick = marketTicks.get(index);
                newest.add(new MarketTick(tick.points(), tick.aur(), tick.at()));
            }
            return List.copyOf(newest);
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
        return locked(() -> marketTicks.stream()
                .filter(tick -> tick.id() > afterId)
                .limit(limit)
                .toList());
    }

    /** Records the reserves after a change, and drops the oldest ticks beyond {@link StorageSupport#MARKET_TICKS_KEPT}. */
    private void recordTick(MarketState state, Instant at) {
        marketTicks.add(new IndexedMarketTick(
                nextMarketTickId++, state.points(), state.aur(), StorageSupport.micros(at)));
        while (marketTicks.size() > StorageSupport.MARKET_TICKS_KEPT) {
            marketTicks.remove(0);
        }
    }

    @Override
    public CompletableFuture<Optional<MarketState>> loadMarket() {
        return locked(() -> Optional.ofNullable(market));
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
        return locked(() -> summarizeInWindow(budgetsCopy, topLimit, fromDay, toDay, null, null, 0));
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
        return locked(() -> summarizeInWindow(
                budgetsCopy, topLimit, fromBudgetDay, toBudgetDay, since, until, bucketMinutes));
    }

    private TradeSummary summarizeInWindow(
            Map<Identifier, Integer> shopBudgets,
            int topLimit,
            LocalDate fromBudgetDay,
            LocalDate toBudgetDay,
            Instant since,
            Instant until,
            int bucketMinutes) {
        List<TradeSummaryAggregator.TradeRow> trades = new ArrayList<>();
        int recordedCount = 0;
        int reconcileCount = 0;
        for (StoredOperation stored : operations.values()) {
            Operation op = stored.operation();
            if (op.kind() != OperationKind.TRADE) {
                continue;
            }
            if (stored.step() == OperationStep.RECORDED) {
                recordedCount++;
            } else if (stored.step() == OperationStep.RECONCILE) {
                reconcileCount++;
            }
            if (stored.step() != OperationStep.RECORDED && stored.step() != OperationStep.SETTLED) {
                continue;
            }
            if (op.effect() instanceof OperationEffect.TradeSettled trade) {
                boolean matches = since != null
                        ? !op.createdAt().isBefore(since) && !op.createdAt().isAfter(until)
                        : !trade.tradeDay().isBefore(fromBudgetDay) && !trade.tradeDay().isAfter(toBudgetDay);
                if (matches) {
                    trades.add(new TradeSummaryAggregator.TradeRow(
                            op.characterId(), op.revisionId(), op.createdAt(), trade));
                }
            }
        }
        List<TradeSummaryAggregator.BudgetRow> budgets = new ArrayList<>();
        for (Map<TradeBudgetKey, Integer> perChar : tradeBudgets.values()) {
            for (Map.Entry<TradeBudgetKey, Integer> entry : perChar.entrySet()) {
                LocalDate day = entry.getKey().tradeDay();
                if (!day.isBefore(fromBudgetDay) && !day.isAfter(toBudgetDay)) {
                    budgets.add(new TradeSummaryAggregator.BudgetRow(entry.getKey().shopId(), entry.getValue()));
                }
            }
        }
        return TradeSummaryAggregator.aggregate(shopBudgets, topLimit, trades, budgets,
                new TradeSummary.OperationHealth(recordedCount, reconcileCount), bucketMinutes);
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
        Set<OperationStep> wanted = Set.copyOf(steps);
        Optional<OperationCursor> cursor = before.map(
                c -> new OperationCursor(StorageSupport.micros(c.createdAt()), c.operationId()));
        return locked(() -> {
            if (wanted.isEmpty()) {
                return List.of();
            }
            return operations.values().stream()
                    .filter(stored -> stored.operation().kind() == OperationKind.TRADE)
                    .filter(stored -> wanted.contains(stored.step()))
                    .filter(stored -> shopId.isEmpty() || stored.operation().subjectId().equals(shopId.get()))
                    .filter(stored -> characterId.isEmpty() || stored.operation().characterId().equals(characterId.get()))
                    .filter(stored -> cursor.isEmpty() || isBeforeCursor(stored.operation(), cursor.get()))
                    .sorted(NEWEST_FIRST)
                    .limit(limit)
                    .toList();
        });
    }

    private static boolean isBeforeCursor(Operation op, OperationCursor cursor) {
        int cmp = op.createdAt().compareTo(cursor.createdAt());
        return cmp < 0 || (cmp == 0 && op.operationId().toString().compareTo(cursor.operationId().toString()) < 0);
    }

    // RumourStorage

    @Override
    public CompletableFuture<List<StoredRumour>> loadActiveRumours(Instant now) {
        Instant at = StorageSupport.micros(Objects.requireNonNull(now, "now"));
        return locked(() -> rumours.values().stream()
                .filter(r -> r.isActiveAt(at))
                .sorted(RUMOUR_NEWEST_FIRST)
                .toList());
    }

    @Override
    public CompletableFuture<List<StoredRumour>> listRumours(
            Optional<Identifier> circuitId, Optional<RumourStatus> status, Instant now, int limit) {
        if (limit < 1) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("limit must be positive, was " + limit));
        }
        Instant at = StorageSupport.micros(Objects.requireNonNull(now, "now"));
        return locked(() -> rumours.values().stream()
                .filter(r -> circuitId.isEmpty() || r.circuitId().equals(circuitId.get()))
                .map(r -> r.effectiveStatusAt(at) == r.status() ? r : r.withStatus(r.effectiveStatusAt(at)))
                .filter(r -> status.isEmpty() || r.status() == status.get())
                .sorted(RUMOUR_NEWEST_FIRST)
                .limit(limit)
                .toList());
    }

    @Override
    public CompletableFuture<Optional<StoredRumour>> loadRumour(UUID rumourId) {
        Objects.requireNonNull(rumourId, "rumourId");
        return locked(() -> Optional.ofNullable(rumours.get(rumourId)));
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
        return locked(() -> rumours.values().stream()
                .filter(r -> r.id().toString().startsWith(lower))
                .sorted(RUMOUR_NEWEST_FIRST)
                .limit(limit)
                .toList());
    }

    @Override
    public CompletableFuture<List<UUID>> insertRumourAndRotate(StoredRumour rumour, int maxActivePerBoard, Instant now) {
        if (maxActivePerBoard < 1) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("maxActivePerBoard must be at least 1, was " + maxActivePerBoard));
        }
        Instant at = StorageSupport.micros(Objects.requireNonNull(now, "now"));
        return locked(() -> {
            StoredRumour stored = StorageSupport.normalised(rumour);
            if (rumours.containsKey(stored.id())) {
                throw new IllegalArgumentException("Rumour " + stored.id() + " already exists");
            }
            rumours.put(stored.id(), stored);
            List<StoredRumour> active = rumours.values().stream()
                    .filter(r -> r.circuitId().equals(stored.circuitId())
                            && r.anchorKey().equals(stored.anchorKey())
                            && r.isActiveAt(at))
                    .sorted(RUMOUR_NEWEST_FIRST)
                    .toList();
            List<UUID> rotated = new ArrayList<>();
            for (int i = maxActivePerBoard; i < active.size(); i++) {
                StoredRumour old = active.get(i);
                rumours.put(old.id(), old.withStatus(RumourStatus.ROTATED));
                rotated.add(old.id());
            }
            return List.copyOf(rotated);
        });
    }

    @Override
    public CompletableFuture<Boolean> silenceRumour(UUID rumourId, UUID silencedByUuid, Instant silencedAt) {
        Objects.requireNonNull(rumourId, "rumourId");
        Objects.requireNonNull(silencedByUuid, "silencedByUuid");
        Instant at = StorageSupport.micros(Objects.requireNonNull(silencedAt, "silencedAt"));
        return locked(() -> {
            StoredRumour existing = rumours.get(rumourId);
            if (existing == null || existing.status() != RumourStatus.ACTIVE) {
                return false;
            }
            rumours.put(rumourId, existing.silenced(silencedByUuid, at));
            return true;
        });
    }

    @Override
    public CompletableFuture<List<UUID>> moderateRumour(
            UUID rumourId, boolean cascade, String moderatedBy, Optional<String> reason, Instant moderatedAt) {
        Objects.requireNonNull(rumourId, "rumourId");
        Objects.requireNonNull(moderatedBy, "moderatedBy");
        Objects.requireNonNull(reason, "reason");
        Instant at = StorageSupport.micros(Objects.requireNonNull(moderatedAt, "moderatedAt"));
        return locked(() -> {
            StorageSupport.requireNoNul(moderatedBy, "moderatedBy");
            reason.ifPresent(text -> StorageSupport.requireNoNul(text, "reason"));
            StoredRumour target = rumours.get(rumourId);
            if (target == null) {
                return List.of();
            }
            List<UUID> updated = new ArrayList<>();
            if (!cascade) {
                if (target.status() != RumourStatus.MODERATED) {
                    rumours.put(target.id(), target.moderated(moderatedBy, reason, at));
                    updated.add(target.id());
                }
            } else {
                UUID rootId = target.rootOriginId();
                for (StoredRumour candidate : List.copyOf(rumours.values())) {
                    if (candidate.status() != RumourStatus.MODERATED
                            && (candidate.id().equals(rootId) || candidate.rootOriginId().equals(rootId))) {
                        rumours.put(candidate.id(), candidate.moderated(moderatedBy, reason, at));
                        updated.add(candidate.id());
                    }
                }
            }
            return List.copyOf(updated);
        });
    }

    @Override
    public CompletableFuture<Integer> expireRumours(Instant now) {
        Instant at = StorageSupport.micros(Objects.requireNonNull(now, "now"));
        return locked(() -> {
            int count = 0;
            for (StoredRumour candidate : List.copyOf(rumours.values())) {
                if (candidate.status() == RumourStatus.ACTIVE && !candidate.expiresAt().isAfter(at)) {
                    rumours.put(candidate.id(), candidate.withStatus(RumourStatus.EXPIRED));
                    count++;
                }
            }
            return count;
        });
    }

    @Override
    public CompletableFuture<PlayerRumourState> loadPlayerRumourState(UUID playerUuid, Instant now) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Instant at = StorageSupport.micros(Objects.requireNonNull(now, "now"));
        Instant cutoff = at.minus(COOLDOWN_LOOKBACK);
        return locked(() -> {
            Set<UUID> heard = new HashSet<>();
            for (UUID id : rumoursHeard.getOrDefault(playerUuid, Map.of()).keySet()) {
                StoredRumour r = rumours.get(id);
                if (r != null && r.expiresAt().isAfter(at)) {
                    heard.add(id);
                }
            }
            List<RememberedRumour> remembered = rumoursRemembered.getOrDefault(playerUuid, Map.of()).entrySet().stream()
                    .map(entry -> {
                        StoredRumour r = rumours.get(entry.getKey());
                        return r == null ? null : new RememberedRumour(r, entry.getValue());
                    })
                    .filter(item -> item != null
                            && item.rumour().expiresAt().isAfter(at)
                            && item.rumour().status() != RumourStatus.MODERATED)
                    .sorted(Comparator.comparing(RememberedRumour::rememberedAt).reversed()
                            .thenComparing(item -> item.rumour().id().toString(), Comparator.reverseOrder()))
                    .toList();
            Map<Identifier, Instant> lastPost = new HashMap<>();
            for (StoredRumour r : rumours.values()) {
                if (r.authorUuid().equals(playerUuid) && r.createdAt().isAfter(cutoff)) {
                    lastPost.merge(r.circuitId(), r.createdAt(),
                            (a, b) -> a.isAfter(b) ? a : b);
                }
            }
            return new PlayerRumourState(playerUuid, heard, remembered, lastPost);
        });
    }

    @Override
    public CompletableFuture<Void> markRumourHeard(UUID playerUuid, UUID rumourId, Instant heardAt) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(rumourId, "rumourId");
        Instant at = StorageSupport.micros(Objects.requireNonNull(heardAt, "heardAt"));
        return locked(() -> {
            if (rumours.containsKey(rumourId)) {
                rumoursHeard.computeIfAbsent(playerUuid, id -> new HashMap<>()).putIfAbsent(rumourId, at);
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
        Instant at = StorageSupport.micros(Objects.requireNonNull(rememberedAt, "rememberedAt"));
        return locked(() -> {
            if (!rumours.containsKey(rumourId)) {
                return null;
            }
            Map<UUID, Instant> map = rumoursRemembered.computeIfAbsent(playerUuid, id -> new HashMap<>());
            map.put(rumourId, at);
            if (map.size() > maxRemembered) {
                List<Map.Entry<UUID, Instant>> ordered = map.entrySet().stream()
                        .sorted(Comparator.comparing(Map.Entry<UUID, Instant>::getValue).reversed()
                                .thenComparing(e -> e.getKey().toString(), Comparator.reverseOrder()))
                        .toList();
                for (int i = maxRemembered; i < ordered.size(); i++) {
                    map.remove(ordered.get(i).getKey());
                }
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Map<UUID, RumourMute>> loadActiveMutes(Instant now) {
        Instant at = StorageSupport.micros(Objects.requireNonNull(now, "now"));
        return locked(() -> {
            Map<UUID, RumourMute> active = new HashMap<>();
            for (RumourMute mute : rumourMutes.values()) {
                if (mute.isActiveAt(at)) {
                    active.put(mute.playerUuid(), mute);
                }
            }
            return Map.copyOf(active);
        });
    }

    @Override
    public CompletableFuture<Void> upsertMute(RumourMute mute) {
        Objects.requireNonNull(mute, "mute");
        return locked(() -> {
            RumourMute stored = StorageSupport.normalised(mute);
            rumourMutes.put(stored.playerUuid(), stored);
            return null;
        });
    }

    @Override
    public CompletableFuture<Boolean> deleteMute(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return locked(() -> rumourMutes.remove(playerUuid) != null);
    }

    @Override
    public void close() {
        executor.close();
    }

    /** Runs the work on the executor while holding the lock. */
    private <T> CompletableFuture<T> locked(Supplier<T> work) {
        return executor.submit(() -> {
            synchronized (lock) {
                return work.get();
            }
        });
    }

    private Map<Identifier, CommissionState> commissionsOf(UUID characterId) {
        return commissions.computeIfAbsent(characterId, id -> new HashMap<>());
    }

    private Map<Identifier, AchievementState> achievementsOf(UUID characterId) {
        return achievements.computeIfAbsent(characterId, id -> new HashMap<>());
    }

    private Map<CriterionKey, Integer> criteriaOf(UUID characterId) {
        return criteria.computeIfAbsent(characterId, id -> new HashMap<>());
    }

    private Map<TradeBudgetKey, Integer> tradeBudgetsOf(UUID characterId) {
        return tradeBudgets.computeIfAbsent(characterId, id -> new HashMap<>());
    }

    private Map<TradePurchaseKey, Integer> tradePurchasesOf(UUID characterId) {
        return tradePurchases.computeIfAbsent(characterId, id -> new HashMap<>());
    }

    /**
     * The budget row a trade leaves: its shop and day's row at the value after the trade, when the trade paid anything. Reads
     * only, so an overflowing sum throws before any change.
     */
    private Map<TradeBudgetKey, Integer> budgetsAfter(UUID character, OperationEffect.TradeSettled trade) {
        Map<TradeBudgetKey, Integer> rows = new HashMap<>();
        if (trade.aurPaid() > 0) {
            TradeBudgetKey key = new TradeBudgetKey(trade.shopId(), trade.tradeDay());
            int stored = tradeBudgets.getOrDefault(character, Map.of()).getOrDefault(key, 0);
            rows.put(key, Math.addExact(stored, trade.aurPaid()));
        }
        return rows;
    }

    /**
     * The purchase rows a trade leaves, at their values after the trade. A trade that buys the same offer twice adds both
     * counts. Reads only, so an overflowing sum throws before any change.
     */
    private Map<TradePurchaseKey, Integer> purchasesAfter(UUID character, OperationEffect.TradeSettled trade) {
        Map<TradePurchaseKey, Integer> stored = tradePurchases.getOrDefault(character, Map.of());
        Map<TradePurchaseKey, Integer> rows = new HashMap<>();
        for (OperationEffect.TradeSettled.Purchase purchase : trade.purchases()) {
            TradePurchaseKey key = new TradePurchaseKey(trade.shopId(), purchase.offerId(), purchase.period());
            int current = rows.getOrDefault(key, stored.getOrDefault(key, 0));
            rows.put(key, Math.addExact(current, purchase.count()));
        }
        return rows;
    }

    /**
     * The market row a trade leaves, when the trade moves a reserve and the market exists. Without a market the deltas
     * are dropped. The reserves are the exact sum. Reads only, so an overflowing sum throws before any change.
     */
    private Optional<MarketState> marketAfter(OperationEffect.TradeSettled trade) {
        if (market == null || (trade.marketPoints() == 0 && trade.marketAur() == 0)) {
            return Optional.empty();
        }
        return Optional.of(new MarketState(
                Math.addExact(market.points(), trade.marketPoints()),
                Math.addExact(market.aur(), trade.marketAur()),
                market.restockedDay()));
    }

    /** Whether a purchase row counts from {@code fromDay}: a per-character row always does, a per-day row when its day is not before it. */
    private static boolean purchaseCounts(String period, LocalDate fromDay) {
        return period.equals(StorageSupport.CHARACTER_PERIOD) || !LocalDate.parse(period).isBefore(fromDay);
    }

    private void removeCriteria(UUID characterId, Identifier achievementId) {
        Map<CriterionKey, Integer> counts = criteria.get(characterId);
        if (counts != null) {
            counts.keySet().removeIf(key -> key.achievementId().equals(achievementId));
        }
    }

    /**
     * The row a turn-in leaves: the commission is settled, keeping the accepted time and revision of a row that exists.
     * Reads only, so it can run before any change.
     */
    private CommissionState settledRow(Operation operation, OperationEffect.CommissionSettled settled) {
        CommissionState existing =
                commissions.getOrDefault(operation.characterId(), Map.of()).get(settled.commissionId());
        Instant acceptedAt = existing == null ? operation.createdAt() : existing.acceptedAt();
        long revisionId = existing == null ? operation.revisionId() : existing.revisionId();
        return new CommissionState(settled.commissionId(), settled.status(), 0,
                acceptedAt, Optional.of(operation.createdAt()), settled.cooldownUntil(), revisionId);
    }

    /**
     * The row an earn leaves: the count goes up by one, the tier keeps the highest, and the availability is the earn's, unless
     * the stored tier is above the earn's tier, when the stored availability stays. Reads only, so an overflowing count throws
     * before any change.
     */
    private AchievementState earnedRow(Operation operation, OperationEffect.AchievementEarned earned) {
        AchievementState existing = achievements.getOrDefault(operation.characterId(), Map.of())
                .get(earned.achievementId());
        int tier = existing == null ? earned.tier() : Math.max(existing.tier(), earned.tier());
        int earnCount = existing == null ? 1 : Math.addExact(existing.earnCount(), 1);
        Optional<Instant> availableAt = existing != null && existing.tier() > earned.tier()
                ? existing.availableAt()
                : earned.availableAt();
        return new AchievementState(earned.achievementId(), tier, earnCount,
                Optional.of(operation.createdAt()), availableAt);
    }
}
