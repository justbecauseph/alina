package town.lampas.alina.rumour.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import town.lampas.alina.Alina;
import town.lampas.alina.api.AlinaServices;
import town.lampas.alina.content.AlinaContent;
import town.lampas.alina.rumour.RumourModule;
import town.lampas.alina.rumour.RumourText;
import town.lampas.alina.storage.RumourStatus;
import town.lampas.alina.storage.StoredRumour;

/**
 * Staff commands under {@code /alina rumour} ({@link Commands#LEVEL_GAMEMASTERS}):
 * <ul>
 *   <li>{@code /alina rumour list [circuit] [--all]}</li>
 *   <li>{@code /alina rumour remove <id> [--cascade] [reason]}</li>
 *   <li>{@code /alina rumour mute <player> <duration|permanent> [reason]}</li>
 *   <li>{@code /alina rumour unmute <player>}</li>
 * </ul>
 */
public final class RumourCommands {
    private static final Predicate<CommandSourceStack> GAMEMASTERS =
            Commands.hasPermission(Commands.LEVEL_GAMEMASTERS);
    private static final int LIST_LIMIT = 30;
    private static final Pattern SHORT_DURATION = Pattern.compile("^(\\d+)([smhd])$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DASHED_UUID =
            Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private RumourCommands() {}

    public static void init() {
        CommandRegistrationCallback.EVENT.register(RumourCommands::register);
    }

    private static void register(
            CommandDispatcher<CommandSourceStack> dispatcher,
            CommandBuildContext buildContext,
            Commands.CommandSelection selection) {
        dispatcher.register(Commands.literal("alina")
                .requires(GAMEMASTERS)
                .then(Commands.literal("rumour")
                        .requires(GAMEMASTERS)
                        .then(Commands.literal("list")
                                .executes(ctx -> list(ctx, Optional.empty(), false))
                                .then(Commands.literal("--all")
                                        .executes(ctx -> list(ctx, Optional.empty(), true)))
                                .then(Commands.argument("circuit", IdentifierArgument.id())
                                        .suggests(RumourCommands::suggestCircuits)
                                        .executes(ctx -> list(
                                                ctx, Optional.of(IdentifierArgument.getId(ctx, "circuit")), false))
                                        .then(Commands.literal("--all")
                                                .executes(ctx -> list(
                                                        ctx, Optional.of(IdentifierArgument.getId(ctx, "circuit")), true)))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(ctx -> remove(ctx, false, Optional.empty()))
                                        .then(Commands.literal("--cascade")
                                                .executes(ctx -> remove(ctx, true, Optional.empty()))
                                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                        .executes(ctx -> remove(
                                                                ctx,
                                                                true,
                                                                Optional.of(StringArgumentType.getString(ctx, "reason"))))))
                                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                .executes(ctx -> remove(
                                                        ctx,
                                                        false,
                                                        Optional.of(StringArgumentType.getString(ctx, "reason")))))))
                        .then(Commands.literal("mute")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests(RumourCommands::suggestPlayers)
                                        .then(Commands.argument("duration", StringArgumentType.word())
                                                .suggests(RumourCommands::suggestDurations)
                                                .executes(ctx -> mute(ctx, Optional.empty()))
                                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                        .executes(ctx -> mute(
                                                                ctx,
                                                                Optional.of(StringArgumentType.getString(ctx, "reason"))))))))
                        .then(Commands.literal("unmute")
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests(RumourCommands::suggestPlayers)
                                        .executes(RumourCommands::unmute)))));
    }

    private static int list(CommandContext<CommandSourceStack> context, Optional<Identifier> circuit, boolean includeAll) {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        Optional<RumourStatus> status = includeAll ? Optional.empty() : Optional.of(RumourStatus.ACTIVE);
        Instant now = RumourModule.service().now();
        AlinaServices.rumourStorage().listRumours(circuit, status, now, LIST_LIMIT).whenComplete((rows, failure) ->
                server.execute(() -> {
                    if (failure != null) {
                        source.sendFailure(Component.literal("Could not list rumours: " + failure.getMessage()));
                        return;
                    }
                    if (rows.isEmpty()) {
                        source.sendSuccess(() -> Component.literal("No matching rumours found."), false);
                        return;
                    }
                    source.sendSuccess(
                            () -> Component.literal("Rumours (" + rows.size() + (includeAll ? ", all statuses" : ", active") + "):"),
                            false);
                    for (StoredRumour r : rows) {
                        String shortId = r.id().toString().substring(0, 8);
                        String anon = r.anonymous() ? " [ANON]" : "";
                        String hops = r.hopCount() > 0 ? " [hop:" + r.hopCount() + "]" : "";
                        String line = shortId + " [" + r.status() + "] " + r.circuitId()
                                + " (" + r.originLabel() + ") by " + r.authorNameSnapshot()
                                + " (" + r.authorUuid() + ")" + anon + hops + ": \"" + r.body() + "\"";
                        source.sendSuccess(() -> Component.literal(line), false);
                    }
                }));
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> context, boolean cascade, Optional<String> reason) {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        String rawId = StringArgumentType.getString(context, "id").trim();
        String actor = source.getTextName();
        Optional<String> cleanReason = reason.map(String::trim).filter(s -> !s.isEmpty());

        resolveRumourId(rawId).whenComplete((resolution, failure) -> server.execute(() -> {
            if (failure != null) {
                source.sendFailure(Component.literal("Could not look up rumour '" + rawId + "': " + failure.getMessage()));
                return;
            }
            if (resolution.error() != null) {
                source.sendFailure(Component.literal(resolution.error()));
                return;
            }
            UUID targetId = resolution.id();
            RumourModule.service().moderate(targetId, cascade, actor, cleanReason).whenComplete((removed, modFailure) ->
                    server.execute(() -> {
                        if (modFailure != null) {
                            source.sendFailure(Component.literal("Could not remove rumour: " + modFailure.getMessage()));
                            return;
                        }
                        if (removed.isEmpty()) {
                            source.sendFailure(Component.literal("Rumour " + targetId + " was already moderated or missing."));
                            return;
                        }
                        Alina.LOGGER.info("Alina rumour {} moderated by {} (cascade={}, count={}, reason={})",
                                targetId, actor, cascade, removed.size(), cleanReason.orElse(""));
                        source.sendSuccess(() -> Component.literal(
                                "Moderated " + removed.size() + " rumour(s) starting from "
                                        + targetId.toString().substring(0, 8)
                                        + (cascade ? " (cascade)" : "") + "."), true);
                    }));
        }));
        return 1;
    }

    private static int mute(CommandContext<CommandSourceStack> context, Optional<String> reason) {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        String targetToken = StringArgumentType.getString(context, "player").trim();
        String durationToken = StringArgumentType.getString(context, "duration").trim();
        String actor = source.getTextName();
        Optional<String> cleanReason = reason.map(String::trim).filter(s -> !s.isEmpty());

        Optional<UUID> targetUuid = resolvePlayerUuid(server, targetToken);
        if (targetUuid.isEmpty()) {
            source.sendFailure(Component.literal("Unknown online player or UUID: " + targetToken));
            return 0;
        }
        Optional<Optional<Duration>> parsedDuration = parseDurationOrPermanent(durationToken);
        if (parsedDuration.isEmpty()) {
            source.sendFailure(Component.literal(
                    "Invalid duration '" + durationToken + "'. Use e.g. 30m, 1h, 24h, 7d, PT2H, or permanent."));
            return 0;
        }
        Optional<Duration> duration = parsedDuration.get();
        UUID uuid = targetUuid.get();
        RumourModule.service().mute(uuid, actor, duration, cleanReason).whenComplete((mute, failure) ->
                server.execute(() -> {
                    if (failure != null) {
                        source.sendFailure(Component.literal("Could not mute player: " + failure.getMessage()));
                        return;
                    }
                    String span = duration.map(RumourText::formatDuration).orElse("permanent");
                    Alina.LOGGER.info("Alina rumour mute applied to {} by {} ({}, reason={})",
                            uuid, actor, span, cleanReason.orElse(""));
                    source.sendSuccess(() -> Component.literal(
                            "Muted " + targetToken + " (" + uuid + ") from rumours (" + span + ")."), true);
                }));
        return 1;
    }

    private static int unmute(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        String targetToken = StringArgumentType.getString(context, "player").trim();
        String actor = source.getTextName();

        Optional<UUID> targetUuid = resolvePlayerUuid(server, targetToken);
        if (targetUuid.isEmpty()) {
            source.sendFailure(Component.literal("Unknown online player or UUID: " + targetToken));
            return 0;
        }
        UUID uuid = targetUuid.get();
        RumourModule.service().unmute(uuid).whenComplete((removed, failure) -> server.execute(() -> {
            if (failure != null) {
                source.sendFailure(Component.literal("Could not unmute player: " + failure.getMessage()));
                return;
            }
            if (!Boolean.TRUE.equals(removed)) {
                source.sendFailure(Component.literal(targetToken + " (" + uuid + ") was not muted."));
                return;
            }
            Alina.LOGGER.info("Alina rumour mute removed from {} by {}", uuid, actor);
            source.sendSuccess(() -> Component.literal("Unmuted " + targetToken + " (" + uuid + ") from rumours."), true);
        }));
        return 1;
    }

    private record IdResolution(UUID id, String error) {}

    private static CompletableFuture<IdResolution> resolveRumourId(String rawId) {
        if (DASHED_UUID.matcher(rawId).matches()) {
            UUID exact = UUID.fromString(rawId);
            return AlinaServices.rumourStorage().loadRumour(exact)
                    .thenApply(found -> found.isPresent()
                            ? new IdResolution(exact, null)
                            : new IdResolution(null, "No rumour found with id " + exact + "."));
        }
        if (rawId.length() < 4) {
            return CompletableFuture.completedFuture(
                    new IdResolution(null, "Provide a full UUID or at least 4 hex characters of the rumour id."));
        }
        return AlinaServices.rumourStorage().findRumoursByIdPrefix(rawId, 5).thenApply(matches -> {
            if (matches.isEmpty()) {
                return new IdResolution(null, "No rumour found matching prefix '" + rawId + "'.");
            }
            if (matches.size() > 1) {
                String ids = matches.stream()
                        .map(r -> r.id().toString().substring(0, 8))
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("");
                return new IdResolution(null, "Ambiguous rumour id prefix '" + rawId + "'; matches: " + ids);
            }
            return new IdResolution(matches.getFirst().id(), null);
        });
    }

    private static Optional<UUID> resolvePlayerUuid(MinecraftServer server, String token) {
        if (DASHED_UUID.matcher(token).matches()) {
            return Optional.of(UUID.fromString(token));
        }
        ServerPlayer online = server.getPlayerList().getPlayerByName(token);
        if (online != null) {
            return Optional.of(online.getUUID());
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getGameProfile().name().equalsIgnoreCase(token)) {
                return Optional.of(player.getUUID());
            }
        }
        return Optional.empty();
    }

    /**
     * Parses a duration string or {@code permanent}. Outer empty = invalid; inner empty = permanent.
     */
    static Optional<Optional<Duration>> parseDurationOrPermanent(String token) {
        if (token.equalsIgnoreCase("permanent") || token.equalsIgnoreCase("perm")) {
            return Optional.of(Optional.empty());
        }
        Matcher shortMatch = SHORT_DURATION.matcher(token);
        if (shortMatch.matches()) {
            long amount = Long.parseLong(shortMatch.group(1));
            if (amount <= 0) {
                return Optional.empty();
            }
            Duration duration = switch (shortMatch.group(2).toLowerCase(Locale.ROOT)) {
                case "s" -> Duration.ofSeconds(amount);
                case "m" -> Duration.ofMinutes(amount);
                case "h" -> Duration.ofHours(amount);
                case "d" -> Duration.ofDays(amount);
                default -> null;
            };
            return duration == null ? Optional.empty() : Optional.of(Optional.of(duration));
        }
        try {
            Duration iso = Duration.parse(token.toUpperCase(Locale.ROOT));
            if (iso.isNegative() || iso.isZero()) {
                return Optional.empty();
            }
            return Optional.of(Optional.of(iso));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static CompletableFuture<Suggestions> suggestCircuits(
            CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggestResource(AlinaContent.rumours().circuits().keySet(), builder);
    }

    private static CompletableFuture<Suggestions> suggestPlayers(
            CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggest(context.getSource().getOnlinePlayerNames(), builder);
    }

    private static CompletableFuture<Suggestions> suggestDurations(
            CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggest(List.of("30m", "1h", "24h", "7d", "permanent"), builder);
    }
}
