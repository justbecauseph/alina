package town.lampas.alina.rumour;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import town.lampas.alina.Alina;
import town.lampas.alina.content.RumoursContent;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.content.TradeContent.Denomination;
import town.lampas.alina.rumour.RumourRefusal.Reason;
import town.lampas.alina.rumour.network.RememberedRumourView;
import town.lampas.alina.rumour.network.RumourOpenPayload;
import town.lampas.alina.rumour.network.RumourResultPayload;
import town.lampas.alina.settlement.SettlementRequest;
import town.lampas.alina.settlement.SettlementService;
import town.lampas.alina.storage.OperationEffect;
import town.lampas.alina.storage.OperationKind;
import town.lampas.alina.storage.PlayerRumourState;
import town.lampas.alina.storage.RememberedRumour;
import town.lampas.alina.storage.RumourMute;
import town.lampas.alina.storage.RumourStatus;
import town.lampas.alina.storage.RumourStorage;
import town.lampas.alina.storage.StoredRumour;
import town.lampas.alina.trade.pricing.InventoryFit;
import town.lampas.alina.trade.pricing.Take;
import town.lampas.alina.trade.pricing.Wallet;
import town.lampas.haruhi.api.HaruhiServices;
import town.lampas.haruhi.dialogue.api.DialogueAnchor;

/**
 * Core server-thread engine for the Tavern Rumour Mill (RUMOUR-MILL-PLAN §3–§6).
 *
 * <p>Active board state and mutes are cached in memory and reconciled against {@link RumourStorage} asynchronously; no
 * database I/O ever blocks the server thread. All physical Aur fees (post, spread, one-time unlock listen, and hush)
 * settle through {@link SettlementService} using {@link Wallet} and {@link InventoryFit}.
 */
public final class RumourService {
    public static final long RETRY_TICKS = 100;
    public static final long EXPIRE_SWEEP_TICKS = 1200;
    public static final double INTERLOCUTOR_REACH = 8.0;

    private static final Comparator<StoredRumour> NEWEST_FIRST = Comparator
            .comparing(StoredRumour::createdAt).reversed()
            .thenComparing(r -> r.id().toString(), Comparator.reverseOrder());

    private record BoardKey(Identifier circuitId, String anchorKey) {}

    private record DeferredOpen(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor,
            Optional<Identifier> thenGraph) {}

    private static final class ConversationState {
        Identifier circuitId;
        String anchorKey;
        Optional<UUID> currentRumourId = Optional.empty();
        boolean justHushed;
        final Set<UUID> shownThisVisit = new HashSet<>();

        ConversationState(Identifier circuitId, String anchorKey) {
            this.circuitId = circuitId;
            this.anchorKey = anchorKey;
        }

        boolean matches(Identifier circuit, String anchor) {
            return circuitId.equals(circuit) && anchorKey.equals(anchor);
        }
    }

    private static final class PlayerLedger {
        final UUID playerId;
        boolean loaded;
        boolean loadInFlight;
        long loadGeneration;
        long retryAt;
        final Set<UUID> heard = new HashSet<>();
        final LinkedHashMap<UUID, RememberedRumour> remembered = new LinkedHashMap<>();
        final Map<Identifier, Instant> lastPostByCircuit = new HashMap<>();
        @Nullable ConversationState conversation;

        PlayerLedger(UUID playerId) {
            this.playerId = playerId;
        }
    }

    private static final class ScreenSession {
        final int id;
        final ServerPlayer player;
        final Identifier circuitId;
        final String anchorKey;
        final String originLabel;
        final long revision;
        final Optional<Entity> interlocutor;
        final Optional<DialogueAnchor> anchor;
        final Optional<Identifier> thenGraph;
        boolean submitted;

        ScreenSession(
                int id,
                ServerPlayer player,
                Identifier circuitId,
                String anchorKey,
                String originLabel,
                long revision,
                Optional<Entity> interlocutor,
                Optional<DialogueAnchor> anchor,
                Optional<Identifier> thenGraph) {
            this.id = id;
            this.player = player;
            this.circuitId = circuitId;
            this.anchorKey = anchorKey;
            this.originLabel = originLabel;
            this.revision = revision;
            this.interlocutor = interlocutor;
            this.anchor = anchor;
            this.thenGraph = thenGraph;
        }
    }

    private final MinecraftServer server;
    private final RumourStorage storage;
    private final SettlementService settlement;
    private final Supplier<RumoursContent> contentSource;
    private final Supplier<List<Denomination>> currencySource;
    private final LongSupplier revisionId;
    private final Clock clock;
    private final Supplier<? extends Collection<ServerPlayer>> online;
    private final RumourMessenger messenger;
    private final RumourAnchor.OriginLabelResolver originResolver;

    private final Map<BoardKey, List<StoredRumour>> activeByBoard = new HashMap<>();
    private final Map<UUID, StoredRumour> rumoursById = new HashMap<>();
    private final Map<UUID, RumourMute> mutesByPlayer = new HashMap<>();
    private final Map<UUID, PlayerLedger> ledgers = new HashMap<>();
    private final Map<UUID, ScreenSession> sessions = new HashMap<>();
    private final List<DeferredOpen> deferred = new ArrayList<>();

    private boolean globalLoaded;
    private boolean globalLoadInFlight;
    private long globalRetryAt;
    private long globalGeneration;
    private long loadGenerations;
    private int nextSessionId = 1;
    private long ticks;
    private boolean stopped;

    public RumourService(
            MinecraftServer server,
            RumourStorage storage,
            SettlementService settlement,
            Supplier<RumoursContent> contentSource,
            Supplier<List<Denomination>> currencySource,
            LongSupplier revisionId,
            Clock clock,
            Supplier<? extends Collection<ServerPlayer>> online,
            RumourMessenger messenger,
            RumourAnchor.OriginLabelResolver originResolver) {
        this.server = Objects.requireNonNull(server, "server");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.settlement = Objects.requireNonNull(settlement, "settlement");
        this.contentSource = Objects.requireNonNull(contentSource, "contentSource");
        this.currencySource = Objects.requireNonNull(currencySource, "currencySource");
        this.revisionId = Objects.requireNonNull(revisionId, "revisionId");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.online = Objects.requireNonNull(online, "online");
        this.messenger = Objects.requireNonNull(messenger, "messenger");
        this.originResolver = Objects.requireNonNull(originResolver, "originResolver");
    }

    public Instant now() {
        return clock.instant();
    }

    public RumoursContent content() {
        return contentSource.get();
    }

    public boolean isLoaded() {
        requireServerThread();
        return globalLoaded;
    }

    public boolean isPlayerLoaded(ServerPlayer player) {
        requireServerThread();
        PlayerLedger ledger = ledgers.get(player.getUUID());
        return ledger != null && ledger.loaded;
    }

    public void join(ServerPlayer player) {
        requireServerThread();
        UUID id = player.getUUID();
        ledgers.put(id, new PlayerLedger(id));
        sessions.remove(id);
        deferred.removeIf(open -> open.player().getUUID().equals(id));
    }

    public void leave(ServerPlayer player) {
        requireServerThread();
        UUID id = player.getUUID();
        ledgers.remove(id);
        sessions.remove(id);
        deferred.removeIf(open -> open.player().getUUID().equals(id));
    }

    public void contentActivated() {
        requireServerThread();
        sessions.clear();
        for (PlayerLedger ledger : ledgers.values()) {
            ledger.conversation = null;
        }
    }

    public void stop() {
        requireServerThread();
        stopped = true;
        globalGeneration++;
        sessions.clear();
        ledgers.clear();
        deferred.clear();
        activeByBoard.clear();
        rumoursById.clear();
        mutesByPlayer.clear();
        globalLoaded = false;
        globalLoadInFlight = false;
    }

    public void tick() {
        requireServerThread();
        if (stopped) {
            return;
        }
        ticks++;
        if (!globalLoaded && !globalLoadInFlight && ticks >= globalRetryAt) {
            startGlobalLoad();
        }
        drainDeferred();
        for (ServerPlayer player : List.copyOf(online.get())) {
            PlayerLedger ledger = ledgers.get(player.getUUID());
            if (ledger != null && !ledger.loaded && !ledger.loadInFlight && ticks >= ledger.retryAt) {
                startPlayerLoad(ledger, player);
            }
        }
        for (ScreenSession session : List.copyOf(sessions.values())) {
            if (!sessionValid(session)) {
                sessions.remove(session.player.getUUID());
            }
        }
        if (globalLoaded && ticks % EXPIRE_SWEEP_TICKS == 0) {
            sweepExpired();
        }
    }

    // -------------------------------------------------------------------------
    // Dialogue API (called by town.lampas.alina.rumour.dialogue)
    // -------------------------------------------------------------------------

    /**
     * Resolves the spoken text for {@code alina:rumour/speak}.
     * Returns empty when active rumours exist and the player has not selected one yet so the node's static text shows.
     * Returns the circuit's {@code empty_text} when the board has zero active rumours.
     * Returns the hush acknowledgement or rendered rumour literal component when one is active in the conversation.
     */
    public Optional<Component> speak(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor) {
        requireServerThread();
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return Optional.of(RumourText.unknownCircuit());
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return Optional.of(RumourText.loading());
        }
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        ConversationState conv = conversationFor(ledger, circuitId, anchorKey);
        if (conv.justHushed) {
            return Optional.of(RumourText.hushed());
        }
        if (conv.currentRumourId.isPresent()) {
            UUID currentId = conv.currentRumourId.get();
            StoredRumour current = rumoursById.get(currentId);
            Instant now = clock.instant();
            if (current != null && current.isActiveAt(now)) {
                return Optional.of(RumourText.renderRumour(circuit, current));
            }
            conv.currentRumourId = Optional.empty();
        }
        List<StoredRumour> active = activeOnBoard(circuitId, anchorKey, clock.instant());
        if (active.isEmpty()) {
            return Optional.of(Component.literal(circuit.emptyText()));
        }
        return Optional.empty();
    }

    /** Snapshot of the current board and conversation state for building dialogue choices. */
    public record DialogueBoardView(
            boolean ready,
            @Nullable Circuit circuit,
            String anchorKey,
            int unheardCount,
            int heardCount,
            @Nullable StoredRumour currentRumour,
            boolean currentRemembered,
            long carriedAur) {}

    public DialogueBoardView dialogueBoardView(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor) {
        requireServerThread();
        Circuit circuit = content().circuits().get(circuitId);
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (circuit == null || !globalLoaded || ledger == null || !ledger.loaded) {
            return new DialogueBoardView(false, circuit, "", 0, 0, null, false, 0);
        }
        Instant now = clock.instant();
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        ConversationState conv = conversationFor(ledger, circuitId, anchorKey);
        List<StoredRumour> active = activeOnBoard(circuitId, anchorKey, now);
        int unheard = 0;
        int heard = 0;
        for (StoredRumour rumour : active) {
            if (ledger.heard.contains(rumour.id())) {
                heard++;
            } else {
                unheard++;
            }
        }
        StoredRumour current = null;
        if (conv.currentRumourId.isPresent()) {
            StoredRumour candidate = rumoursById.get(conv.currentRumourId.get());
            if (candidate != null && candidate.isActiveAt(now)
                    && candidate.circuitId().equals(circuitId)
                    && candidate.anchorKey().equals(anchorKey)) {
                current = candidate;
            } else {
                conv.currentRumourId = Optional.empty();
            }
        }
        boolean currentRemembered = current != null && ledger.remembered.containsKey(current.id());
        return new DialogueBoardView(
                true, circuit, anchorKey, unheard, heard, current, currentRemembered, carriedAur(player));
    }

    public boolean hasAnyActive(
            Identifier circuitId, Optional<Entity> interlocutor, Optional<DialogueAnchor> anchor) {
        requireServerThread();
        if (!globalLoaded) {
            return false;
        }
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return false;
        }
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        return !activeOnBoard(circuitId, anchorKey, clock.instant()).isEmpty();
    }

    public boolean hasNewUnheard(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor) {
        requireServerThread();
        if (!globalLoaded) {
            return false;
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        Circuit circuit = content().circuits().get(circuitId);
        if (ledger == null || !ledger.loaded || circuit == null) {
            return false;
        }
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        for (StoredRumour rumour : activeOnBoard(circuitId, anchorKey, clock.instant())) {
            if (!ledger.heard.contains(rumour.id())) {
                return true;
            }
        }
        return false;
    }

    /** Clears the player's dialogue browsing state (e.g. when pressing Back). */
    public void clearConversation(ServerPlayer player) {
        requireServerThread();
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (ledger != null) {
            ledger.conversation = null;
        }
    }

    /**
     * Unlocks the newest unheard active rumour on the board, charging {@code listen_cost} via
     * {@link SettlementService} ONLY once per unheard rumour. Charges 0 Aur if the board has no unheard rumours.
     */
    public RumourOutcome hearNew(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor) {
        requireServerThread();
        if (!alive(player)) {
            return RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed()));
        }
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return RumourOutcome.refused(new RumourRefusal(Reason.UNKNOWN_CIRCUIT, RumourText.unknownCircuit()));
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return RumourOutcome.refused(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        Instant now = clock.instant();
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        ConversationState conv = conversationFor(ledger, circuitId, anchorKey);
        StoredRumour next = null;
        for (StoredRumour candidate : activeOnBoard(circuitId, anchorKey, now)) {
            if (!ledger.heard.contains(candidate.id())) {
                next = candidate;
                break;
            }
        }
        if (next == null) {
            conv.justHushed = false;
            return RumourOutcome.refused(new RumourRefusal(Reason.GONE, Component.literal(circuit.emptyText())));
        }
        Optional<RumourRefusal> paymentRefusal =
                settleFee(player, circuitId, "listen", circuit.listenCost(), Optional.of(next.id()));
        if (paymentRefusal.isPresent()) {
            return RumourOutcome.refused(paymentRefusal.get());
        }
        ledger.heard.add(next.id());
        conv.currentRumourId = Optional.of(next.id());
        conv.justHushed = false;
        conv.shownThisVisit.add(next.id());
        UUID rumourId = next.id();
        storage.markRumourHeard(player.getUUID(), rumourId, now).whenComplete((ignored, failure) -> {
            if (failure != null) {
                Alina.LOGGER.warn("Alina could not persist rumour_heard ({}, {})", player.getUUID(), rumourId, failure);
            }
        });
        return RumourOutcome.ok(RumourText.renderRumour(circuit, next));
    }

    /**
     * Cycles through already-heard active rumours on this board, newest first, for 0 Aur.
     */
    public RumourOutcome revisitHeard(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor) {
        requireServerThread();
        if (!alive(player)) {
            return RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed()));
        }
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return RumourOutcome.refused(new RumourRefusal(Reason.UNKNOWN_CIRCUIT, RumourText.unknownCircuit()));
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return RumourOutcome.refused(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        Instant now = clock.instant();
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        ConversationState conv = conversationFor(ledger, circuitId, anchorKey);
        List<StoredRumour> heardActive = activeOnBoard(circuitId, anchorKey, now).stream()
                .filter(r -> ledger.heard.contains(r.id()))
                .toList();
        if (heardActive.isEmpty()) {
            conv.currentRumourId = Optional.empty();
            conv.justHushed = false;
            return RumourOutcome.refused(new RumourRefusal(Reason.GONE, Component.literal(circuit.emptyText())));
        }
        StoredRumour chosen = null;
        for (StoredRumour candidate : heardActive) {
            if (!conv.shownThisVisit.contains(candidate.id())) {
                chosen = candidate;
                break;
            }
        }
        if (chosen == null) {
            UUID previousId = conv.currentRumourId.orElse(null);
            conv.shownThisVisit.clear();
            for (StoredRumour candidate : heardActive) {
                if (!candidate.id().equals(previousId)) {
                    chosen = candidate;
                    break;
                }
            }
            if (chosen == null) {
                chosen = heardActive.getFirst();
            }
        }
        conv.currentRumourId = Optional.of(chosen.id());
        conv.justHushed = false;
        conv.shownThisVisit.add(chosen.id());
        return RumourOutcome.ok(RumourText.renderRumour(circuit, chosen));
    }

    /** Saves the currently spoken rumour into the player's rumour memory (evicting oldest past cap). */
    public RumourOutcome rememberCurrent(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor) {
        requireServerThread();
        if (!alive(player)) {
            return RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed()));
        }
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return RumourOutcome.refused(new RumourRefusal(Reason.UNKNOWN_CIRCUIT, RumourText.unknownCircuit()));
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return RumourOutcome.refused(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        ConversationState conv = conversationFor(ledger, circuitId, anchorKey);
        if (conv.currentRumourId.isEmpty()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.GONE, RumourText.rumourGone()));
        }
        return rememberRumour(player, conv.currentRumourId.get());
    }

    /** Direct helper to remember a specific unexpired, non-moderated rumour by id. */
    public RumourOutcome rememberRumour(ServerPlayer player, UUID rumourId) {
        requireServerThread();
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return RumourOutcome.refused(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        Instant now = clock.instant();
        StoredRumour rumour = rumoursById.get(rumourId);
        if (rumour == null || !rumour.expiresAt().isAfter(now) || rumour.status() == RumourStatus.MODERATED) {
            return RumourOutcome.refused(new RumourRefusal(Reason.GONE, RumourText.rumourGone()));
        }
        int maxRemembered = content().settings().maxRememberedPerPlayer();
        RememberedRumour entry = new RememberedRumour(rumour, now);
        // Re-insert at front (newest remembered first) by rebuilding LinkedHashMap order
        LinkedHashMap<UUID, RememberedRumour> reordered = new LinkedHashMap<>();
        reordered.put(rumourId, entry);
        for (Map.Entry<UUID, RememberedRumour> existing : ledger.remembered.entrySet()) {
            if (!existing.getKey().equals(rumourId) && reordered.size() < maxRemembered) {
                RememberedRumour val = existing.getValue();
                if (val.rumour().expiresAt().isAfter(now) && val.rumour().status() != RumourStatus.MODERATED) {
                    reordered.put(existing.getKey(), val);
                }
            }
        }
        ledger.remembered.clear();
        ledger.remembered.putAll(reordered);
        storage.rememberRumour(player.getUUID(), rumourId, now, maxRemembered).whenComplete((ignored, failure) -> {
            if (failure != null) {
                Alina.LOGGER.warn("Alina could not persist rumour_memory ({}, {})", player.getUUID(), rumourId, failure);
            }
        });
        return RumourOutcome.ok(RumourText.remembered());
    }

    /**
     * Pay to Hush: settles {@code silence_cost} via {@link SettlementService} and marks the currently spoken rumour
     * {@link RumourStatus#SILENCED} on THIS board/anchor only (spread copies on other boards stay {@code ACTIVE}).
     */
    public RumourOutcome hushCurrent(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor) {
        requireServerThread();
        if (!alive(player)) {
            return RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed()));
        }
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return RumourOutcome.refused(new RumourRefusal(Reason.UNKNOWN_CIRCUIT, RumourText.unknownCircuit()));
        }
        if (circuit.silenceCost().isEmpty()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.HUSH_DISABLED, RumourText.hushDisabled()));
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return RumourOutcome.refused(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        ConversationState conv = conversationFor(ledger, circuitId, anchorKey);
        if (conv.currentRumourId.isEmpty()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.GONE, RumourText.rumourGone()));
        }
        UUID targetId = conv.currentRumourId.get();
        RumourOutcome outcome = hushRumour(player, circuitId, anchorKey, targetId);
        if (outcome.accepted()) {
            conv.currentRumourId = Optional.empty();
            conv.justHushed = true;
        }
        return outcome;
    }

    /** Direct helper to hush one active rumour on a specific board/anchor. */
    public RumourOutcome hushRumour(ServerPlayer player, Identifier circuitId, String anchorKey, UUID rumourId) {
        requireServerThread();
        if (!alive(player)) {
            return RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed()));
        }
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return RumourOutcome.refused(new RumourRefusal(Reason.UNKNOWN_CIRCUIT, RumourText.unknownCircuit()));
        }
        if (circuit.silenceCost().isEmpty()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.HUSH_DISABLED, RumourText.hushDisabled()));
        }
        if (!globalLoaded) {
            return RumourOutcome.refused(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        Instant now = clock.instant();
        StoredRumour target = rumoursById.get(rumourId);
        if (target == null
                || !target.isActiveAt(now)
                || !target.circuitId().equals(circuitId)
                || !target.anchorKey().equals(anchorKey)) {
            return RumourOutcome.refused(new RumourRefusal(Reason.GONE, RumourText.rumourGone()));
        }
        Optional<RumourRefusal> paymentRefusal =
                settleFee(player, circuitId, "hush", circuit.silenceCost().getAsInt(), Optional.of(rumourId));
        if (paymentRefusal.isPresent()) {
            return RumourOutcome.refused(paymentRefusal.get());
        }
        StoredRumour silenced = target.silenced(player.getUUID(), now);
        rumoursById.put(rumourId, silenced);
        removeFromBoard(new BoardKey(circuitId, anchorKey), rumourId);
        storage.silenceRumour(rumourId, player.getUUID(), now).whenComplete((updated, failure) -> {
            if (failure != null) {
                Alina.LOGGER.warn("Alina could not persist silenceRumour {}", rumourId, failure);
            }
        });
        return RumourOutcome.ok(RumourText.hushed());
    }

    // -------------------------------------------------------------------------
    // Screen open / post / spread / close
    // -------------------------------------------------------------------------

    /** Queues opening {@code LeaveRumourScreen} on the next server tick so Haruhi dialogue closes cleanly first. */
    public void openNextTick(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor,
            Optional<Identifier> thenGraph) {
        requireServerThread();
        deferred.add(new DeferredOpen(player, circuitId, interlocutor, anchor, thenGraph));
    }

    /** Opens {@code LeaveRumourScreen} immediately for the player. Returns empty on success or a refusal. */
    public Optional<RumourRefusal> openScreen(
            ServerPlayer player,
            Identifier circuitId,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor,
            Optional<Identifier> thenGraph) {
        requireServerThread();
        if (!alive(player)) {
            sessions.remove(player.getUUID());
            return Optional.of(new RumourRefusal(Reason.CLOSED, RumourText.closed()));
        }
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return Optional.of(new RumourRefusal(Reason.UNKNOWN_CIRCUIT, RumourText.unknownCircuit()));
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return Optional.of(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        if (!messenger.canOpen(player)) {
            return Optional.of(new RumourRefusal(Reason.CANNOT_OPEN, RumourText.cannotOpen()));
        }
        Instant now = clock.instant();
        String anchorKey = RumourAnchor.anchorKey(circuit.scope(), interlocutor, anchor);
        String originLabel = RumourAnchor.originLabel(circuit, interlocutor, anchor, originResolver);
        ScreenSession session = new ScreenSession(
                nextSessionId++,
                player,
                circuitId,
                anchorKey,
                originLabel,
                revisionId.getAsLong(),
                interlocutor,
                anchor,
                thenGraph);
        sessions.put(player.getUUID(), session);

        String resolvedName = resolvedPlayerName(player);
        long carriedAur = carriedAur(player);
        long cooldownRemainingSec = cooldownRemaining(ledger, circuit, now).map(Duration::toSeconds).orElse(0L);
        int activeCount = activeCountForPlayer(player.getUUID(), circuitId, anchorKey, now);
        Optional<String> mutedReason = activeMute(player.getUUID(), now)
                .map(mute -> mute.reason().orElse(""));
        List<RememberedRumourView> rememberedViews = eligibleRememberedViews(ledger, circuitId, anchorKey, now);

        messenger.open(player, new RumourOpenPayload(
                session.id,
                circuitId,
                circuit.label(),
                circuit.postCost(),
                circuit.spreadCost(),
                circuit.maxLength(),
                circuit.anonymousLabel(),
                resolvedName,
                carriedAur,
                cooldownRemainingSec,
                activeCount,
                circuit.maxActivePerPlayer(),
                mutedReason,
                rememberedViews,
                thenGraph));
        return Optional.empty();
    }

    /** Handles a client {@code RumourPostPayload} submission. */
    public RumourOutcome post(ServerPlayer player, int sessionId, String rawBody, boolean anonymous) {
        requireServerThread();
        if (!alive(player)) {
            sessions.remove(player.getUUID());
            return replyResult(player, sessionId, RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed())), true);
        }
        ScreenSession session = currentSession(player, sessionId);
        if (session == null || session.submitted) {
            return replyResult(player, sessionId, RumourOutcome.refused(new RumourRefusal(Reason.NO_SESSION, RumourText.closed())), true);
        }
        if (!sessionValid(session)) {
            sessions.remove(player.getUUID());
            return replyResult(player, sessionId, RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed())), true);
        }
        RumourOutcome outcome = postDirect(
                player, session.circuitId, session.anchorKey, session.originLabel, rawBody, anonymous);
        if (outcome.accepted()) {
            session.submitted = true;
            return replyResult(player, sessionId, outcome, true);
        }
        return replyResult(player, sessionId, outcome, false);
    }

    /** Direct server-side rumour post (also used by GameTests). */
    public RumourOutcome postDirect(
            ServerPlayer player,
            Identifier circuitId,
            String anchorKey,
            String originLabel,
            String rawBody,
            boolean anonymous) {
        requireServerThread();
        if (!alive(player)) {
            return RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed()));
        }
        Circuit circuit = content().circuits().get(circuitId);
        if (circuit == null) {
            return RumourOutcome.refused(new RumourRefusal(Reason.UNKNOWN_CIRCUIT, RumourText.unknownCircuit()));
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return RumourOutcome.refused(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        Instant now = clock.instant();
        Optional<RumourMute> mute = activeMute(player.getUUID(), now);
        if (mute.isPresent()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.MUTED, RumourText.muted(mute.get().reason().orElse(""))));
        }
        Optional<Duration> cooldown = cooldownRemaining(ledger, circuit, now);
        if (cooldown.isPresent()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.COOLDOWN, RumourText.cooldown(cooldown.get())));
        }
        int activeCount = activeCountForPlayer(player.getUUID(), circuitId, anchorKey, now);
        if (activeCount >= circuit.maxActivePerPlayer()) {
            return RumourOutcome.refused(
                    new RumourRefusal(Reason.ACTIVE_CAP, RumourText.activeCapReached(circuit.maxActivePerPlayer())));
        }
        String cleaned = RumourSanitizer.cleanSingleLine(rawBody);
        if (cleaned.isEmpty()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.EMPTY_BODY, RumourText.emptyBody()));
        }
        if (cleaned.length() > circuit.maxLength()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.TOO_LONG, RumourText.tooLong(circuit.maxLength())));
        }

        UUID rumourId = UUID.randomUUID();
        Optional<RumourRefusal> paymentRefusal =
                settleFee(player, circuitId, "post", circuit.postCost(), Optional.of(rumourId));
        if (paymentRefusal.isPresent()) {
            return RumourOutcome.refused(paymentRefusal.get());
        }

        StoredRumour created = new StoredRumour(
                rumourId,
                circuitId,
                anchorKey,
                originLabel,
                player.getUUID(),
                resolvedPlayerName(player),
                anonymous,
                cleaned,
                Optional.empty(),
                0,
                RumourStatus.ACTIVE,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                now,
                now.plus(circuit.ttl()));
        recordPublishedRumour(player, ledger, circuit, created, now);
        return RumourOutcome.ok(RumourText.posted());
    }

    /** Handles a client {@code RumourSpreadPayload} submission. */
    public RumourOutcome spread(ServerPlayer player, int sessionId, UUID sourceRumourId, boolean anonymous) {
        requireServerThread();
        if (!alive(player)) {
            sessions.remove(player.getUUID());
            return replyResult(player, sessionId, RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed())), true);
        }
        ScreenSession session = currentSession(player, sessionId);
        if (session == null || session.submitted) {
            return replyResult(player, sessionId, RumourOutcome.refused(new RumourRefusal(Reason.NO_SESSION, RumourText.closed())), true);
        }
        if (!sessionValid(session)) {
            sessions.remove(player.getUUID());
            return replyResult(player, sessionId, RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed())), true);
        }
        RumourOutcome outcome = spreadDirect(
                player, session.circuitId, session.anchorKey, sourceRumourId, anonymous);
        if (outcome.accepted()) {
            session.submitted = true;
            return replyResult(player, sessionId, outcome, true);
        }
        return replyResult(player, sessionId, outcome, false);
    }

    /** Direct server-side rumour spread (also used by GameTests). */
    public RumourOutcome spreadDirect(
            ServerPlayer player,
            Identifier targetCircuitId,
            String targetAnchorKey,
            UUID sourceRumourId,
            boolean anonymous) {
        requireServerThread();
        if (!alive(player)) {
            return RumourOutcome.refused(new RumourRefusal(Reason.CLOSED, RumourText.closed()));
        }
        Circuit circuit = content().circuits().get(targetCircuitId);
        if (circuit == null) {
            return RumourOutcome.refused(new RumourRefusal(Reason.UNKNOWN_CIRCUIT, RumourText.unknownCircuit()));
        }
        PlayerLedger ledger = ledgers.get(player.getUUID());
        if (!globalLoaded || ledger == null || !ledger.loaded) {
            return RumourOutcome.refused(new RumourRefusal(Reason.LOADING, RumourText.loading()));
        }
        Instant now = clock.instant();
        Optional<RumourMute> mute = activeMute(player.getUUID(), now);
        if (mute.isPresent()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.MUTED, RumourText.muted(mute.get().reason().orElse(""))));
        }
        Optional<Duration> cooldown = cooldownRemaining(ledger, circuit, now);
        if (cooldown.isPresent()) {
            return RumourOutcome.refused(new RumourRefusal(Reason.COOLDOWN, RumourText.cooldown(cooldown.get())));
        }
        int activeCount = activeCountForPlayer(player.getUUID(), targetCircuitId, targetAnchorKey, now);
        if (activeCount >= circuit.maxActivePerPlayer()) {
            return RumourOutcome.refused(
                    new RumourRefusal(Reason.ACTIVE_CAP, RumourText.activeCapReached(circuit.maxActivePerPlayer())));
        }
        RememberedRumour remembered = ledger.remembered.get(sourceRumourId);
        if (remembered == null
                || !remembered.rumour().expiresAt().isAfter(now)
                || remembered.rumour().status() == RumourStatus.MODERATED) {
            return RumourOutcome.refused(new RumourRefusal(Reason.NOT_REMEMBERED, RumourText.notRemembered()));
        }
        StoredRumour source = remembered.rumour();
        UUID rootOriginId = source.rootOriginId();
        for (StoredRumour existing : activeOnBoard(targetCircuitId, targetAnchorKey, now)) {
            if (existing.rootOriginId().equals(rootOriginId)) {
                return RumourOutcome.refused(new RumourRefusal(Reason.ALREADY_ON_BOARD, RumourText.alreadyOnBoard()));
            }
        }
        // Enforce target circuit's maxLength in case destination has a tighter cap than source.
        String body = source.body();
        if (body.length() > circuit.maxLength()) {
            body = body.substring(0, circuit.maxLength()).trim();
        }
        UUID newId = UUID.randomUUID();
        Optional<RumourRefusal> paymentRefusal =
                settleFee(player, targetCircuitId, "spread", circuit.spreadCost(), Optional.of(newId));
        if (paymentRefusal.isPresent()) {
            return RumourOutcome.refused(paymentRefusal.get());
        }
        StoredRumour spread = new StoredRumour(
                newId,
                targetCircuitId,
                targetAnchorKey,
                source.originLabel(),
                player.getUUID(),
                resolvedPlayerName(player),
                anonymous,
                body,
                Optional.of(rootOriginId),
                source.hopCount() + 1,
                RumourStatus.ACTIVE,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                now,
                now.plus(circuit.ttl()));
        recordPublishedRumour(player, ledger, circuit, spread, now);
        return RumourOutcome.ok(RumourText.spread());
    }

    /** Handles {@code RumourClosePayload}: closes the screen session and reopens optional {@code then} dialogue graph. */
    public void closeScreen(ServerPlayer player, int sessionId) {
        requireServerThread();
        ScreenSession session = currentSession(player, sessionId);
        if (session == null) {
            return;
        }
        sessions.remove(player.getUUID());
        if (!alive(player)) {
            return;
        }
        session.thenGraph.ifPresent(graph -> {
            if (session.anchor.isPresent()) {
                if (session.anchor.get().holds(player)) {
                    HaruhiServices.dialogue().openAt(player, graph, session.anchor.get());
                }
            } else if (session.interlocutor.isPresent()) {
                Entity entity = session.interlocutor.get();
                if (interlocutorInReach(player, entity)) {
                    HaruhiServices.dialogue().open(player, graph, entity);
                }
            } else {
                HaruhiServices.dialogue().open(player, graph, null);
            }
        });
    }

    // -------------------------------------------------------------------------
    // Staff / Management RPC operations
    // -------------------------------------------------------------------------

    /** Active rumours on a specific board (for tests & diagnostics). */
    public List<StoredRumour> activeRumours(Identifier circuitId, String anchorKey) {
        requireServerThread();
        return activeOnBoard(circuitId, anchorKey, clock.instant());
    }

    /** Moderates a rumour (and optionally every spread copy sharing {@code origin_rumour_id}). */
    public CompletableFuture<List<UUID>> moderate(
            UUID rumourId, boolean cascade, String actor, Optional<String> reason) {
        Instant now = clock.instant();
        CompletableFuture<List<UUID>> done = new CompletableFuture<>();
        storage.moderateRumour(rumourId, cascade, actor, reason, now).whenComplete((removedIds, failure) -> {
            if (failure != null) {
                done.completeExceptionally(failure);
                return;
            }
            server.execute(() -> {
                if (server.isSameThread() && !stopped) {
                    evictModerated(removedIds, actor, reason, now);
                }
                done.complete(removedIds);
            });
        });
        return done;
    }

    /** Mutes a player from posting or spreading rumours. Empty {@code duration} means permanent. */
    public CompletableFuture<RumourMute> mute(
            UUID playerUuid, String actor, Optional<Duration> duration, Optional<String> reason) {
        Instant now = clock.instant();
        Optional<Instant> expiresAt = duration.map(now::plus);
        RumourMute mute = new RumourMute(playerUuid, actor, reason, now, expiresAt);
        CompletableFuture<RumourMute> done = new CompletableFuture<>();
        storage.upsertMute(mute).whenComplete((ignored, failure) -> {
            if (failure != null) {
                done.completeExceptionally(failure);
                return;
            }
            server.execute(() -> {
                if (server.isSameThread() && !stopped) {
                    mutesByPlayer.put(playerUuid, mute);
                }
                done.complete(mute);
            });
        });
        return done;
    }

    /** Unmutes a player. Completes with true if an active mute existed. */
    public CompletableFuture<Boolean> unmute(UUID playerUuid) {
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        storage.deleteMute(playerUuid).whenComplete((removed, failure) -> {
            if (failure != null) {
                done.completeExceptionally(failure);
                return;
            }
            server.execute(() -> {
                if (server.isSameThread() && !stopped) {
                    mutesByPlayer.remove(playerUuid);
                }
                done.complete(Boolean.TRUE.equals(removed));
            });
        });
        return done;
    }

    public List<RumourMute> activeMutes() {
        requireServerThread();
        Instant now = clock.instant();
        return mutesByPlayer.values().stream()
                .filter(mute -> mute.isActiveAt(now))
                .sorted(Comparator.comparing(RumourMute::mutedAt).reversed())
                .toList();
    }

    // -------------------------------------------------------------------------
    // Internals
    // -------------------------------------------------------------------------

    private void recordPublishedRumour(
            ServerPlayer player, PlayerLedger ledger, Circuit circuit, StoredRumour rumour, Instant now) {
        BoardKey boardKey = new BoardKey(rumour.circuitId(), rumour.anchorKey());
        List<StoredRumour> board = activeByBoard.computeIfAbsent(boardKey, k -> new ArrayList<>());
        board.removeIf(existing -> !existing.isActiveAt(now));
        board.add(0, rumour);
        board.sort(NEWEST_FIRST);
        rumoursById.put(rumour.id(), rumour);
        while (board.size() > circuit.maxActivePerBoard()) {
            StoredRumour rotated = board.remove(board.size() - 1);
            rumoursById.put(rotated.id(), rotated.withStatus(RumourStatus.ROTATED));
        }
        ledger.heard.add(rumour.id());
        ledger.lastPostByCircuit.put(circuit.id(), now);

        UUID playerUuid = player.getUUID();
        UUID rumourId = rumour.id();
        storage.insertRumourAndRotate(rumour, circuit.maxActivePerBoard(), now)
                .thenCompose(rotated -> storage.markRumourHeard(playerUuid, rumourId, now))
                .whenComplete((ignored, failure) -> {
                    if (failure != null) {
                        Alina.LOGGER.error("Alina failed to persist rumour {} for {}", rumourId, playerUuid, failure);
                    }
                });
    }

    private Optional<RumourRefusal> settleFee(
            ServerPlayer player, Identifier circuitId, String action, int cost, Optional<UUID> rumourId) {
        if (cost <= 0) {
            return Optional.empty();
        }
        List<Denomination> currency = currencySource.get();
        if (currency.isEmpty()) {
            return Optional.of(new RumourRefusal(Reason.CANNOT_AFFORD, RumourText.cannotAfford(cost)));
        }
        Optional<Wallet.Payment> payment = Wallet.plan(player.getInventory(), currency, cost);
        if (payment.isEmpty()) {
            return Optional.of(new RumourRefusal(Reason.CANNOT_AFFORD, RumourText.cannotAfford(cost)));
        }
        List<ItemStack> change = payment.get().change() > 0
                ? Wallet.coins(currency, payment.get().change())
                : List.of();
        if (!InventoryFit.fits(player.getInventory(), payment.get().takes(), change)) {
            return Optional.of(new RumourRefusal(Reason.NO_ROOM, RumourText.noRoom()));
        }
        OperationEffect.RumourFeeSettled effect =
                new OperationEffect.RumourFeeSettled(circuitId, action, cost, rumourId);
        List<Take> takes = payment.get().takes();
        SettlementRequest request = new SettlementRequest(
                OperationKind.RUMOUR,
                circuitId,
                0,
                revisionId.getAsLong(),
                Optional.empty(),
                0,
                effect,
                p -> Take.apply(p.getInventory(), takes),
                Optional.empty(),
                Optional.empty(),
                change,
                0);
        Optional<UUID> opId = settlement.begin(player, request);
        if (opId.isEmpty()) {
            return Optional.of(new RumourRefusal(Reason.BUSY, RumourText.busy()));
        }
        return Optional.empty();
    }

    private long carriedAur(ServerPlayer player) {
        List<Denomination> currency = currencySource.get();
        return currency.isEmpty() ? 0L : Wallet.total(player.getInventory(), currency);
    }

    private String resolvedPlayerName(ServerPlayer player) {
        Component name = RumourAuthorNames.nameOf(server, player);
        String raw = name != null ? name.getString() : "";
        String fallback = player.getGameProfile().name();
        return RumourSanitizer.sanitizeAuthorName(raw, fallback);
    }

    private List<StoredRumour> activeOnBoard(Identifier circuitId, String anchorKey, Instant now) {
        List<StoredRumour> list = activeByBoard.get(new BoardKey(circuitId, anchorKey));
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        return list.stream().filter(r -> r.isActiveAt(now)).toList();
    }

    private int activeCountForPlayer(UUID playerUuid, Identifier circuitId, String anchorKey, Instant now) {
        int count = 0;
        for (StoredRumour rumour : activeOnBoard(circuitId, anchorKey, now)) {
            if (rumour.authorUuid().equals(playerUuid)) {
                count++;
            }
        }
        return count;
    }

    private Optional<Duration> cooldownRemaining(PlayerLedger ledger, Circuit circuit, Instant now) {
        if (circuit.postCooldown().isZero()) {
            return Optional.empty();
        }
        Instant last = ledger.lastPostByCircuit.get(circuit.id());
        if (last == null) {
            return Optional.empty();
        }
        Instant readyAt = last.plus(circuit.postCooldown());
        if (!readyAt.isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(Duration.between(now, readyAt));
    }

    private Optional<RumourMute> activeMute(UUID playerUuid, Instant now) {
        RumourMute mute = mutesByPlayer.get(playerUuid);
        if (mute == null) {
            return Optional.empty();
        }
        if (!mute.isActiveAt(now)) {
            mutesByPlayer.remove(playerUuid);
            return Optional.empty();
        }
        return Optional.of(mute);
    }

    private List<RememberedRumourView> eligibleRememberedViews(
            PlayerLedger ledger, Identifier targetCircuitId, String targetAnchorKey, Instant now) {
        Set<UUID> activeOriginsHere = new HashSet<>();
        for (StoredRumour active : activeOnBoard(targetCircuitId, targetAnchorKey, now)) {
            activeOriginsHere.add(active.rootOriginId());
        }
        List<RememberedRumourView> views = new ArrayList<>();
        int max = Math.min(content().settings().maxRememberedPerPlayer(), RumourOpenPayload.MAX_REMEMBERED_WIRE);
        for (RememberedRumour entry : ledger.remembered.values()) {
            StoredRumour r = entry.rumour();
            if (!r.expiresAt().isAfter(now) || r.status() == RumourStatus.MODERATED) {
                continue;
            }
            if (activeOriginsHere.contains(r.rootOriginId())) {
                continue;
            }
            long remainingSeconds = Math.max(0L, Duration.between(now, r.expiresAt()).toSeconds());
            views.add(new RememberedRumourView(r.id(), r.body(), r.originLabel(), r.hopCount(), remainingSeconds));
            if (views.size() >= max) {
                break;
            }
        }
        return List.copyOf(views);
    }

    private void removeFromBoard(BoardKey key, UUID rumourId) {
        List<StoredRumour> list = activeByBoard.get(key);
        if (list != null) {
            list.removeIf(r -> r.id().equals(rumourId));
            if (list.isEmpty()) {
                activeByBoard.remove(key);
            }
        }
    }

    private void evictModerated(List<UUID> moderatedIds, String actor, Optional<String> reason, Instant now) {
        if (moderatedIds.isEmpty()) {
            return;
        }
        Set<UUID> idSet = new HashSet<>(moderatedIds);
        for (UUID id : moderatedIds) {
            StoredRumour existing = rumoursById.get(id);
            if (existing != null) {
                rumoursById.put(id, existing.moderated(actor, reason, now));
                removeFromBoard(new BoardKey(existing.circuitId(), existing.anchorKey()), id);
            }
        }
        for (PlayerLedger ledger : ledgers.values()) {
            for (UUID id : moderatedIds) {
                ledger.remembered.remove(id);
            }
            if (ledger.conversation != null
                    && ledger.conversation.currentRumourId.isPresent()
                    && idSet.contains(ledger.conversation.currentRumourId.get())) {
                ledger.conversation.currentRumourId = Optional.empty();
            }
        }
    }

    private void sweepExpired() {
        Instant now = clock.instant();
        Iterator<Map.Entry<BoardKey, List<StoredRumour>>> it = activeByBoard.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BoardKey, List<StoredRumour>> entry = it.next();
            List<StoredRumour> list = entry.getValue();
            list.removeIf(r -> {
                if (!r.isActiveAt(now)) {
                    if (r.status() == RumourStatus.ACTIVE) {
                        rumoursById.put(r.id(), r.withStatus(RumourStatus.EXPIRED));
                    }
                    return true;
                }
                return false;
            });
            if (list.isEmpty()) {
                it.remove();
            }
        }
        mutesByPlayer.values().removeIf(mute -> !mute.isActiveAt(now));
        storage.expireRumours(now).whenComplete((count, failure) -> {
            if (failure != null) {
                Alina.LOGGER.warn("Alina could not sweep expired rumours in storage", failure);
            }
        });
    }

    private void startGlobalLoad() {
        globalLoadInFlight = true;
        long gen = ++globalGeneration;
        Instant now = clock.instant();
        CompletableFuture<List<StoredRumour>> rumoursFuture = storage.loadActiveRumours(now);
        CompletableFuture<Map<UUID, RumourMute>> mutesFuture = storage.loadActiveMutes(now);
        CompletableFuture.allOf(rumoursFuture, mutesFuture).whenComplete((ignored, failure) -> server.execute(() -> {
            if (!server.isSameThread() || stopped || gen != globalGeneration) {
                return;
            }
            globalLoadInFlight = false;
            if (failure != null) {
                globalRetryAt = ticks + RETRY_TICKS;
                Alina.LOGGER.warn("Alina could not load active rumours/mutes; retrying in 5 seconds", failure);
                return;
            }
            activeByBoard.clear();
            rumoursById.clear();
            for (StoredRumour rumour : rumoursFuture.join()) {
                rumoursById.put(rumour.id(), rumour);
                BoardKey key = new BoardKey(rumour.circuitId(), rumour.anchorKey());
                activeByBoard.computeIfAbsent(key, k -> new ArrayList<>()).add(rumour);
            }
            for (List<StoredRumour> list : activeByBoard.values()) {
                list.sort(NEWEST_FIRST);
            }
            mutesByPlayer.clear();
            mutesByPlayer.putAll(mutesFuture.join());
            globalLoaded = true;
        }));
    }

    private void startPlayerLoad(PlayerLedger ledger, ServerPlayer player) {
        long gen = ++loadGenerations;
        ledger.loadGeneration = gen;
        ledger.loadInFlight = true;
        UUID id = ledger.playerId;
        Instant now = clock.instant();
        storage.loadPlayerRumourState(id, now).whenComplete((state, failure) -> server.execute(() -> {
            if (!server.isSameThread() || stopped) {
                return;
            }
            PlayerLedger current = ledgers.get(id);
            if (current != ledger || current.loadGeneration != gen || liveEntity(id) != player) {
                return;
            }
            current.loadInFlight = false;
            if (failure != null) {
                current.retryAt = ticks + RETRY_TICKS;
                Alina.LOGGER.warn("Alina could not load rumour state for {}; retrying in 5 seconds", id, failure);
                return;
            }
            current.heard.clear();
            current.heard.addAll(state.heardRumourIds());
            current.remembered.clear();
            for (RememberedRumour entry : state.remembered()) {
                current.remembered.put(entry.rumour().id(), entry);
                rumoursById.putIfAbsent(entry.rumour().id(), entry.rumour());
            }
            current.lastPostByCircuit.clear();
            current.lastPostByCircuit.putAll(state.lastPostByCircuit());
            current.loaded = true;
        }));
    }

    private void drainDeferred() {
        if (deferred.isEmpty()) {
            return;
        }
        List<DeferredOpen> pending = List.copyOf(deferred);
        deferred.clear();
        for (DeferredOpen open : pending) {
            if (liveEntity(open.player().getUUID()) != open.player()) {
                continue;
            }
            Optional<RumourRefusal> refusal = openScreen(
                    open.player(), open.circuitId(), open.interlocutor(), open.anchor(), open.thenGraph());
            refusal.ifPresent(r -> open.player().sendSystemMessage(r.message()));
        }
    }

    private ConversationState conversationFor(PlayerLedger ledger, Identifier circuitId, String anchorKey) {
        if (ledger.conversation == null || !ledger.conversation.matches(circuitId, anchorKey)) {
            ledger.conversation = new ConversationState(circuitId, anchorKey);
        }
        return ledger.conversation;
    }

    private @Nullable ScreenSession currentSession(ServerPlayer player, int sessionId) {
        ScreenSession session = sessions.get(player.getUUID());
        return (session != null && session.id == sessionId && session.player == player) ? session : null;
    }

    private boolean sessionValid(ScreenSession session) {
        if (!alive(session.player) || liveEntity(session.player.getUUID()) != session.player) {
            return false;
        }
        if (revisionId.getAsLong() != session.revision || !content().circuits().containsKey(session.circuitId)) {
            return false;
        }
        if (session.anchor.isPresent() && !session.anchor.get().holds(session.player)) {
            return false;
        }
        if (session.interlocutor.isPresent() && !interlocutorInReach(session.player, session.interlocutor.get())) {
            return false;
        }
        return true;
    }

    private static boolean interlocutorInReach(ServerPlayer player, Entity entity) {
        return entity.isAlive()
                && !entity.isRemoved()
                && entity.level() == player.level()
                && entity.position().distanceToSqr(player.position()) <= INTERLOCUTOR_REACH * INTERLOCUTOR_REACH;
    }

    private RumourOutcome replyResult(ServerPlayer player, int sessionId, RumourOutcome outcome, boolean closeScreen) {
        messenger.result(player, new RumourResultPayload(sessionId, outcome.accepted(), outcome.message(), closeScreen));
        return outcome;
    }

    private @Nullable ServerPlayer liveEntity(UUID id) {
        for (ServerPlayer player : online.get()) {
            if (player.getUUID().equals(id)) {
                return player;
            }
        }
        return null;
    }

    private static boolean alive(ServerPlayer player) {
        return player.isAlive() && !player.isRemoved();
    }

    private void requireServerThread() {
        if (!server.isSameThread()) {
            throw new IllegalStateException("Alina rumour service runs on the server thread");
        }
    }
}
