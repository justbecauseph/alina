package town.lampas.alina.rumour.remote;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;
import town.lampas.alina.content.RumoursContent;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.rumour.RumourService;
import town.lampas.alina.storage.RumourMute;
import town.lampas.alina.storage.RumourStatus;
import town.lampas.alina.storage.RumourStorage;
import town.lampas.alina.storage.StoredRumour;

/**
 * Handlers behind the {@code alina:rumour/*} Management Protocol RPCs (RUMOUR-MILL-PLAN §6.2).
 * Runs off the server thread ({@code notOnMainThread()}), hopping to the server thread only for quick content snapshots
 * and live cache updates.
 */
public final class RumourMethods {
    public static final int LIST_DEFAULT = 50;
    public static final int LIST_MAX = 200;
    public static final long MAX_MUTE_SECONDS = Duration.ofDays(3650).toSeconds();
    static final Duration IO_TIMEOUT = Duration.ofSeconds(5);

    @FunctionalInterface
    interface ServerRunner {
        void run(Runnable task) throws Unavailable;
    }

    @FunctionalInterface
    interface ModerateAction {
        CompletableFuture<List<UUID>> moderate(UUID rumourId, boolean cascade, String actor, Optional<String> reason);
    }

    @FunctionalInterface
    interface MuteAction {
        CompletableFuture<RumourMute> mute(UUID playerUuid, String actor, Optional<Duration> duration, Optional<String> reason);
    }

    @FunctionalInterface
    interface UnmuteAction {
        CompletableFuture<Boolean> unmute(UUID playerUuid);
    }

    private final ServerRunner serverThread;
    private final ModerateAction moderateAction;
    private final MuteAction muteAction;
    private final UnmuteAction unmuteAction;
    private final RumourStorage storage;
    private final Supplier<RumoursContent> content;
    private final Clock clock;

    public RumourMethods(
            MinecraftServer server,
            RumourService service,
            RumourStorage storage,
            Supplier<RumoursContent> content,
            Clock clock) {
        this(
                task -> onServerThread(Objects.requireNonNull(server, "server"), task),
                Objects.requireNonNull(service, "service")::moderate,
                service::mute,
                service::unmute,
                storage,
                content,
                clock);
    }

    RumourMethods(
            ServerRunner serverThread,
            ModerateAction moderateAction,
            MuteAction muteAction,
            UnmuteAction unmuteAction,
            RumourStorage storage,
            Supplier<RumoursContent> content,
            Clock clock) {
        this.serverThread = Objects.requireNonNull(serverThread, "serverThread");
        this.moderateAction = Objects.requireNonNull(moderateAction, "moderateAction");
        this.muteAction = Objects.requireNonNull(muteAction, "muteAction");
        this.unmuteAction = Objects.requireNonNull(unmuteAction, "unmuteAction");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.content = Objects.requireNonNull(content, "content");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** {@code alina:rumour/list}: lists rumours with circuit metadata; strips anonymous author identity unless {@code include_authors} is true. */
    public JsonObject list(@Nullable JsonElement param) {
        Optional<Identifier> circuitFilter;
        Optional<RumourStatus> statusFilter;
        int limit;
        boolean includeAuthors;
        try {
            RumourParams params = RumourParams.of(param);
            circuitFilter = params.optionalIdentifier("circuit", "circuitId");
            statusFilter = parseStatus(params.optionalString("status", null));
            limit = (int) Math.min(LIST_MAX, params.optionalWhole("limit", null, 1).orElse(LIST_DEFAULT));
            includeAuthors = params.optionalBool("include_authors", "includeAuthors").orElse(false);
        } catch (RumourParams.Invalid e) {
            return invalid(e);
        }

        RumoursContent snapshot;
        List<StoredRumour> rows;
        try {
            snapshot = snapshot(content);
            rows = await(storage.listRumours(circuitFilter, statusFilter, clock.instant(), limit));
        } catch (Unavailable e) {
            return unavailable(e.getMessage());
        }

        JsonObject answer = ok();
        JsonArray circuitsArray = new JsonArray();
        snapshot.circuits().values().stream()
                .sorted(Comparator.comparing(c -> c.id().toString()))
                .forEach(c -> {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("id", c.id().toString());
                    obj.addProperty("label", c.label());
                    obj.addProperty("scope", c.scope().name().toLowerCase(Locale.ROOT));
                    circuitsArray.add(obj);
                });
        answer.add("circuits", circuitsArray);

        JsonArray rumoursArray = new JsonArray();
        for (StoredRumour row : rows) {
            Circuit circuit = snapshot.circuits().get(row.circuitId());
            rumoursArray.add(rumourObject(row, circuit, includeAuthors));
        }
        answer.add("rumours", rumoursArray);
        return answer;
    }

    /** {@code alina:rumour/remove}: moderates one rumour (and optional spread copies when {@code cascade} is true). */
    public JsonObject remove(@Nullable JsonElement param) {
        UUID rumourId;
        boolean cascade;
        Optional<String> reason;
        String actor;
        try {
            RumourParams params = RumourParams.of(param);
            rumourId = params.requiredUuid("rumour_id", "rumourId");
            cascade = params.optionalBool("cascade", null).orElse(false);
            reason = params.optionalString("reason", null).map(String::trim).filter(s -> !s.isEmpty());
            actor = params.optionalString("actor", null).map(String::trim).filter(s -> !s.isEmpty()).orElse("portal");
        } catch (RumourParams.Invalid e) {
            return invalid(e);
        }

        Optional<StoredRumour> existing;
        List<UUID> removed;
        try {
            existing = await(storage.loadRumour(rumourId));
            if (existing.isEmpty()) {
                JsonObject notFound = status("not_found");
                notFound.addProperty("message", "No rumour found with id " + rumourId);
                return notFound;
            }
            removed = await(moderateAction.moderate(rumourId, cascade, actor, reason));
        } catch (Unavailable e) {
            return unavailable(e.getMessage());
        }

        JsonObject answer = ok();
        answer.addProperty("rumour_id", rumourId.toString());
        answer.addProperty("cascade", cascade);
        answer.addProperty("removed_count", removed.size());
        JsonArray ids = new JsonArray();
        for (UUID id : removed) {
            ids.add(id.toString());
        }
        answer.add("removed_ids", ids);
        return answer;
    }

    /** {@code alina:rumour/mute}: mutes a player from posting/spreading rumours. */
    public JsonObject mute(@Nullable JsonElement param) {
        UUID playerUuid;
        Optional<Duration> duration;
        Optional<String> reason;
        String actor;
        try {
            RumourParams params = RumourParams.of(param);
            playerUuid = params.requiredUuid("player_uuid", "playerUuid");
            OptionalLong durationSeconds = params.optionalWhole("duration_seconds", "durationSeconds", 1);
            if (durationSeconds.isPresent() && durationSeconds.getAsLong() > MAX_MUTE_SECONDS) {
                return invalid("duration_seconds", "duration_seconds must be at most " + MAX_MUTE_SECONDS);
            }
            duration = durationSeconds.isPresent()
                    ? Optional.of(Duration.ofSeconds(durationSeconds.getAsLong()))
                    : Optional.empty();
            reason = params.optionalString("reason", null).map(String::trim).filter(s -> !s.isEmpty());
            actor = params.optionalString("actor", null).map(String::trim).filter(s -> !s.isEmpty()).orElse("portal");
        } catch (RumourParams.Invalid e) {
            return invalid(e);
        }

        RumourMute mute;
        try {
            mute = await(muteAction.mute(playerUuid, actor, duration, reason));
        } catch (Unavailable e) {
            return unavailable(e.getMessage());
        }

        JsonObject answer = ok();
        answer.add("mute", muteObject(mute));
        return answer;
    }

    /** {@code alina:rumour/unmute}: removes a player's rumour mute. */
    public JsonObject unmute(@Nullable JsonElement param) {
        UUID playerUuid;
        try {
            RumourParams params = RumourParams.of(param);
            playerUuid = params.requiredUuid("player_uuid", "playerUuid");
            params.optionalString("actor", null);
        } catch (RumourParams.Invalid e) {
            return invalid(e);
        }

        boolean removed;
        try {
            removed = await(unmuteAction.unmute(playerUuid));
        } catch (Unavailable e) {
            return unavailable(e.getMessage());
        }

        JsonObject answer = ok();
        answer.addProperty("player_uuid", playerUuid.toString());
        answer.addProperty("removed", removed);
        return answer;
    }

    /** {@code alina:rumour/mutes}: lists all currently active mutes. */
    public JsonObject mutes(@Nullable JsonElement param) {
        try {
            RumourParams.of(param);
        } catch (RumourParams.Invalid e) {
            return invalid(e);
        }

        Map<UUID, RumourMute> mutes;
        try {
            mutes = await(storage.loadActiveMutes(clock.instant()));
        } catch (Unavailable e) {
            return unavailable(e.getMessage());
        }

        JsonObject answer = ok();
        JsonArray array = new JsonArray();
        mutes.values().stream()
                .sorted(Comparator.comparing(RumourMute::mutedAt).reversed())
                .forEach(mute -> array.add(muteObject(mute)));
        answer.add("mutes", array);
        return answer;
    }

    private static Optional<RumourStatus> parseStatus(Optional<String> raw) throws RumourParams.Invalid {
        if (raw.isEmpty() || raw.get().isBlank() || raw.get().equalsIgnoreCase("ALL")) {
            return Optional.empty();
        }
        try {
            return Optional.of(RumourStatus.valueOf(raw.get().trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            throw new RumourParams.Invalid(
                    "status", "status must be ACTIVE, EXPIRED, ROTATED, SILENCED, MODERATED or ALL");
        }
    }

    private static JsonObject rumourObject(StoredRumour r, @Nullable Circuit circuit, boolean includeAuthors) {
        JsonObject json = new JsonObject();
        json.addProperty("id", r.id().toString());
        json.addProperty("circuit_id", r.circuitId().toString());
        if (circuit != null) {
            json.addProperty("circuit_label", circuit.label());
        }
        json.addProperty("anchor_key", r.anchorKey());
        json.addProperty("origin_label", r.originLabel());
        json.addProperty("body", r.body());
        json.addProperty("anonymous", r.anonymous());
        json.addProperty("anonymous_label",
                circuit != null ? circuit.anonymousLabel() : RumoursContent.DEFAULT_ANONYMOUS_LABEL);
        if (includeAuthors || !r.anonymous()) {
            json.addProperty("author_uuid", r.authorUuid().toString());
            json.addProperty("author_name_snapshot", r.authorNameSnapshot());
        }
        r.originRumourId().ifPresent(origin -> json.addProperty("origin_rumour_id", origin.toString()));
        json.addProperty("hop_count", r.hopCount());
        json.addProperty("status", r.status().name());
        r.silencedByUuid().ifPresent(id -> json.addProperty("silenced_by_uuid", id.toString()));
        r.silencedAt().ifPresent(at -> json.addProperty("silenced_at", at.toString()));
        r.moderatedBy().ifPresent(by -> json.addProperty("moderated_by", by));
        r.moderationReason().ifPresent(reason -> json.addProperty("moderation_reason", reason));
        r.moderatedAt().ifPresent(at -> json.addProperty("moderated_at", at.toString()));
        json.addProperty("created_at", r.createdAt().toString());
        json.addProperty("expires_at", r.expiresAt().toString());
        return json;
    }

    private static JsonObject muteObject(RumourMute mute) {
        JsonObject json = new JsonObject();
        json.addProperty("player_uuid", mute.playerUuid().toString());
        json.addProperty("muted_by", mute.mutedBy());
        mute.reason().ifPresent(reason -> json.addProperty("reason", reason));
        json.addProperty("muted_at", mute.mutedAt().toString());
        mute.expiresAt().ifPresent(at -> json.addProperty("expires_at", at.toString()));
        return json;
    }

    private <T> T snapshot(Supplier<T> supplier) throws Unavailable {
        AtomicReference<T> result = new AtomicReference<>();
        serverThread.run(() -> result.set(supplier.get()));
        return result.get();
    }

    private static void onServerThread(MinecraftServer server, Runnable task) throws Unavailable {
        if (server.isSameThread()) {
            task.run();
            return;
        }
        CompletableFuture<Void> future = new CompletableFuture<>();
        server.execute(() -> {
            if (!server.isSameThread()) {
                future.completeExceptionally(new IllegalStateException("The server has stopped"));
                return;
            }
            try {
                task.run();
                future.complete(null);
            } catch (Throwable error) {
                future.completeExceptionally(error);
            }
        });
        await(future);
    }

    private static <T> T await(CompletableFuture<T> future) throws Unavailable {
        try {
            return future.get(IO_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new Unavailable("Rumour operation did not answer within " + IO_TIMEOUT.toSeconds() + " seconds");
        } catch (ExecutionException e) {
            throw new Unavailable("Rumour operation failed: " + describe(unwrap(e.getCause())));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("Interrupted while running rumour operation");
        }
    }

    static final class Unavailable extends Exception {
        Unavailable(String message) {
            super(message, null, false, false);
        }
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static String describe(Throwable error) {
        return error.getMessage() == null ? error.getClass().getName() : error.getMessage();
    }

    private static JsonObject ok() {
        return status("ok");
    }

    private static JsonObject unavailable(String message) {
        JsonObject answer = status("unavailable");
        answer.addProperty("message", message);
        return answer;
    }

    private static JsonObject invalid(RumourParams.Invalid invalid) {
        return invalid(invalid.field(), invalid.getMessage());
    }

    private static JsonObject invalid(String field, String message) {
        JsonObject answer = status("invalid");
        answer.addProperty("field", field);
        answer.addProperty("message", message);
        return answer;
    }

    private static JsonObject status(String status) {
        JsonObject answer = new JsonObject();
        answer.addProperty("status", status);
        return answer;
    }
}
