package town.lampas.alina.content;

import com.google.gson.JsonElement;
import com.mojang.serialization.DataResult;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.resources.Identifier;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.content.RumoursContent.Scope;
import town.lampas.alina.content.RumoursContent.Settings;
import town.lampas.haruhi.content.api.ExtensionContext;

/** Reads and validates the {@code alina:rumours} extension (RUMOUR-MILL-PLAN §3). */
final class RumoursReader {
    static final Set<String> RUMOURS_KEYS = Set.of("settings", "circuits");
    static final Set<String> SETTINGS_KEYS = Set.of("max_remembered_per_player");
    static final Set<String> CIRCUIT_KEYS = Set.of(
            "label",
            "scope",
            "post_cost",
            "spread_cost",
            "listen_cost",
            "silence_cost",
            "ttl",
            "max_length",
            "post_cooldown",
            "max_active_per_player",
            "max_active_per_board",
            "anonymous_label",
            "signed_template",
            "anonymous_template",
            "spread_template",
            "empty_text");

    static final int MIN_COST = 0;
    static final int MAX_COST = 1000;
    static final int MIN_SILENCE_COST = 1;
    static final int MAX_SILENCE_COST = 10_000;
    static final Duration MIN_TTL = Duration.ofHours(1);
    static final Duration MAX_TTL = Duration.ofHours(168);
    static final int MIN_LENGTH = 40;
    static final int MAX_LENGTH = 240;
    static final Duration MIN_COOLDOWN = Duration.ZERO;
    static final Duration MAX_COOLDOWN = Duration.ofHours(24);
    static final int MIN_ACTIVE_PER_PLAYER = 1;
    static final int MAX_ACTIVE_PER_PLAYER = 5;
    static final int MIN_ACTIVE_PER_BOARD = 1;
    static final int MAX_ACTIVE_PER_BOARD = 50;
    static final int MAX_LABEL_LENGTH = 64;
    static final int MAX_TEMPLATE_LENGTH = 512;

    private RumoursReader() {}

    static Optional<RumoursContent> read(JsonElement value, ExtensionContext haruhiContext) {
        CountingContext context = new CountingContext(haruhiContext);
        String where = "extension " + context.id();
        Optional<Section> root = Section.of(value, where, context);
        if (root.isEmpty()) {
            return Optional.empty();
        }
        Section section = root.get();
        section.allowOnly(RUMOURS_KEYS);

        Settings settings = section.has("settings")
                ? readSettings(section.raw("settings"), where + ", settings", context)
                        .orElse(RumoursContent.DEFAULT_SETTINGS)
                : RumoursContent.DEFAULT_SETTINGS;

        Map<String, JsonElement> circuitEntries = section.entries("circuits");
        Map<Identifier, Circuit> circuits = readCircuits(section, circuitEntries, where, context);
        return Optional.of(new RumoursContent(settings, circuits));
    }

    private static Optional<Settings> readSettings(JsonElement value, String where, CountingContext context) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section settings = parsed.get();
        settings.allowOnly(SETTINGS_KEYS);
        int mark = context.count();
        Optional<Integer> maxRemembered = settings.optional(
                "max_remembered_per_player",
                integerBetween(RumoursContent.MIN_MAX_REMEMBERED, RumoursContent.MAX_MAX_REMEMBERED));
        if (context.count() > mark) {
            return Optional.empty();
        }
        return Optional.of(new Settings(maxRemembered.orElse(RumoursContent.DEFAULT_MAX_REMEMBERED)));
    }

    private static Map<Identifier, Circuit> readCircuits(
            Section root, Map<String, JsonElement> entries, String where, CountingContext context) {
        Map<Identifier, Circuit> circuits = new LinkedHashMap<>();
        Map<Identifier, String> claimed = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : entries.entrySet()) {
            Identifier id = Json.keyId(entry.getKey());
            if (id == null) {
                root.add("circuits key '" + entry.getKey() + "' is not a valid id");
                continue;
            }
            if (GuildReader.claim(claimed, id, entry.getKey(), "circuits", root)) {
                readCircuit(id, entry.getValue(), where + ", circuit " + id, context)
                        .ifPresent(circuit -> circuits.put(id, circuit));
            }
        }
        return circuits;
    }

    private static Optional<Circuit> readCircuit(
            Identifier id, JsonElement value, String where, CountingContext context) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section circuit = parsed.get();
        circuit.allowOnly(CIRCUIT_KEYS);
        int mark = context.count();

        Optional<String> label = circuit.required("label", boundedString(MAX_LABEL_LENGTH));
        Optional<Scope> scope = circuit.required("scope", RumoursReader::scope);
        Optional<Integer> postCost = circuit.optional("post_cost", integerBetween(MIN_COST, MAX_COST));
        Optional<Integer> spreadCost = circuit.optional("spread_cost", integerBetween(MIN_COST, MAX_COST));
        Optional<Integer> listenCost = circuit.optional("listen_cost", integerBetween(MIN_COST, MAX_COST));

        // Explicit null disables Pay to Hush; omitting the field uses the locked default (25 Aur).
        OptionalInt silenceCost;
        if (circuit.json().has("silence_cost")) {
            if (circuit.raw("silence_cost").isJsonNull()) {
                silenceCost = OptionalInt.empty();
            } else {
                Optional<Integer> parsedSilence =
                        circuit.optional("silence_cost", integerBetween(MIN_SILENCE_COST, MAX_SILENCE_COST));
                silenceCost = parsedSilence.isPresent() ? OptionalInt.of(parsedSilence.get()) : OptionalInt.empty();
            }
        } else {
            silenceCost = OptionalInt.of(RumoursContent.DEFAULT_SILENCE_COST);
        }

        Optional<Duration> ttl = circuit.optional("ttl", durationBetween(MIN_TTL, MAX_TTL, false));
        Optional<Integer> maxLength = circuit.optional("max_length", integerBetween(MIN_LENGTH, MAX_LENGTH));
        Optional<Duration> postCooldown =
                circuit.optional("post_cooldown", durationBetween(MIN_COOLDOWN, MAX_COOLDOWN, true));
        Optional<Integer> maxActivePerPlayer = circuit.optional(
                "max_active_per_player", integerBetween(MIN_ACTIVE_PER_PLAYER, MAX_ACTIVE_PER_PLAYER));
        Optional<Integer> maxActivePerBoard = circuit.optional(
                "max_active_per_board", integerBetween(MIN_ACTIVE_PER_BOARD, MAX_ACTIVE_PER_BOARD));

        Optional<String> anonymousLabel = circuit.optional("anonymous_label", boundedString(MAX_LABEL_LENGTH));
        Optional<String> signedTemplate = circuit.optional("signed_template", boundedString(MAX_TEMPLATE_LENGTH));
        Optional<String> anonymousTemplate = circuit.optional("anonymous_template", boundedString(MAX_TEMPLATE_LENGTH));
        Optional<String> spreadTemplate = circuit.optional("spread_template", boundedString(MAX_TEMPLATE_LENGTH));
        Optional<String> emptyText = circuit.optional("empty_text", boundedString(MAX_TEMPLATE_LENGTH));

        if (label.isEmpty() || scope.isEmpty() || context.count() > mark) {
            return Optional.empty();
        }

        return Optional.of(new Circuit(
                id,
                label.get(),
                scope.get(),
                postCost.orElse(RumoursContent.DEFAULT_POST_COST),
                spreadCost.orElse(RumoursContent.DEFAULT_SPREAD_COST),
                listenCost.orElse(RumoursContent.DEFAULT_LISTEN_COST),
                silenceCost,
                ttl.orElse(RumoursContent.DEFAULT_TTL),
                maxLength.orElse(RumoursContent.DEFAULT_MAX_LENGTH),
                postCooldown.orElse(RumoursContent.DEFAULT_POST_COOLDOWN),
                maxActivePerPlayer.orElse(RumoursContent.DEFAULT_MAX_ACTIVE_PER_PLAYER),
                maxActivePerBoard.orElse(RumoursContent.DEFAULT_MAX_ACTIVE_PER_BOARD),
                anonymousLabel.orElse(RumoursContent.DEFAULT_ANONYMOUS_LABEL),
                signedTemplate.orElse(RumoursContent.DEFAULT_SIGNED_TEMPLATE),
                anonymousTemplate.orElse(RumoursContent.DEFAULT_ANONYMOUS_TEMPLATE),
                spreadTemplate.orElse(RumoursContent.DEFAULT_SPREAD_TEMPLATE),
                emptyText.orElse(RumoursContent.DEFAULT_EMPTY_TEXT)));
    }

    private static DataResult<Scope> scope(JsonElement value) {
        return Json.string(value).flatMap(text -> switch (text) {
            case "shared" -> DataResult.success(Scope.SHARED);
            case "local" -> DataResult.success(Scope.LOCAL);
            default -> DataResult.error(() -> "must be shared or local");
        });
    }

    private static Function<JsonElement, DataResult<String>> boundedString(int maxLength) {
        return value -> Json.nonEmptyString(value).flatMap(text -> {
            if (text.isBlank()) {
                return DataResult.error(() -> "must not be blank");
            }
            if (text.length() > maxLength) {
                return DataResult.error(() -> "must be at most " + maxLength + " characters");
            }
            return DataResult.success(text);
        });
    }

    private static Function<JsonElement, DataResult<Integer>> integerBetween(int minimum, int maximum) {
        return value -> Json.integer(value).flatMap(number -> {
            if (number < minimum) {
                return DataResult.error(() -> "must be at least " + minimum);
            }
            if (number > maximum) {
                return DataResult.error(() -> "must be at most " + maximum);
            }
            return DataResult.success(number);
        });
    }

    private static Function<JsonElement, DataResult<Duration>> durationBetween(
            Duration minimum, Duration maximum, boolean allowZero) {
        return value -> Json.string(value).flatMap(text -> {
            try {
                Duration duration = Duration.parse(text);
                if (duration.isNegative() || (!allowZero && duration.isZero())) {
                    return DataResult.error(() -> allowZero
                            ? "must be a non-negative duration"
                            : "must be a positive duration");
                }
                if (duration.compareTo(minimum) < 0) {
                    return DataResult.error(() -> "must be at least " + minimum);
                }
                if (duration.compareTo(maximum) > 0) {
                    return DataResult.error(() -> "must be at most " + maximum);
                }
                return DataResult.success(duration);
            } catch (DateTimeParseException e) {
                return DataResult.error(() -> "'" + text + "' is not an ISO-8601 duration such as PT48H");
            }
        });
    }
}
