package town.lampas.alina.content;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import net.minecraft.resources.Identifier;

/**
 * The parsed {@code alina:rumours} extension: global rumour settings and the configured rumour circuits. Immutable.
 *
 * @param settings global rumour settings (such as {@code max_remembered_per_player})
 * @param circuits the rumour circuits of this bundle, by id
 */
public record RumoursContent(Settings settings, Map<Identifier, Circuit> circuits) {
    public static final int DEFAULT_MAX_REMEMBERED = 5;
    public static final int MIN_MAX_REMEMBERED = 1;
    public static final int MAX_MAX_REMEMBERED = 20;

    public static final int DEFAULT_POST_COST = 5;
    public static final int DEFAULT_SPREAD_COST = 2;
    public static final int DEFAULT_LISTEN_COST = 1;
    public static final int DEFAULT_SILENCE_COST = 25;
    public static final Duration DEFAULT_TTL = Duration.ofHours(48);
    public static final int DEFAULT_MAX_LENGTH = 160;
    public static final Duration DEFAULT_POST_COOLDOWN = Duration.ofMinutes(30);
    public static final int DEFAULT_MAX_ACTIVE_PER_PLAYER = 1;
    public static final int DEFAULT_MAX_ACTIVE_PER_BOARD = 15;

    public static final String DEFAULT_ANONYMOUS_LABEL = "a quiet regular";
    public static final String DEFAULT_SIGNED_TEMPLATE = "Word from {speaker}: \"{text}\"";
    public static final String DEFAULT_ANONYMOUS_TEMPLATE = "Someone whispered ({anon}): \"{text}\"";
    public static final String DEFAULT_SPREAD_TEMPLATE = "Word travelled from {origin} via {speaker}: \"{text}\"";
    public static final String DEFAULT_EMPTY_TEXT =
            "Quiet night. Keep your coin — nobody's left a word here lately.";

    public static final Settings DEFAULT_SETTINGS = new Settings(DEFAULT_MAX_REMEMBERED);
    public static final RumoursContent EMPTY = new RumoursContent(DEFAULT_SETTINGS, Map.of());

    public RumoursContent {
        Objects.requireNonNull(settings, "settings");
        circuits = Map.copyOf(circuits);
    }

    /** Global settings for the Tavern Rumour Mill. */
    public record Settings(int maxRememberedPerPlayer) {
        public Settings {
            if (maxRememberedPerPlayer < MIN_MAX_REMEMBERED || maxRememberedPerPlayer > MAX_MAX_REMEMBERED) {
                throw new IllegalArgumentException(
                        "maxRememberedPerPlayer must be between " + MIN_MAX_REMEMBERED + " and " + MAX_MAX_REMEMBERED
                                + ", was " + maxRememberedPerPlayer);
            }
        }
    }

    /** How a circuit's rumour board is scoped. */
    public enum Scope {
        /** All NPCs wired to the circuit share one pool ({@code anchor_key = ""}). */
        SHARED,
        /** Keyed by individual NPC entity UUID or block anchor so every tavern/receptionist keeps its own board. */
        LOCAL
    }

    /**
     * One rumour circuit configuration.
     *
     * @param id circuit identifier (e.g. {@code lampas:magic_carpet})
     * @param label human-readable circuit label (e.g. {@code The Magic Carpet})
     * @param scope {@link Scope#SHARED} or {@link Scope#LOCAL}
     * @param postCost physical Aur to whisper a new rumour ({@code 0..1000})
     * @param spreadCost physical Aur to spread a remembered rumour ({@code 0..1000})
     * @param listenCost physical Aur to unlock one unheard rumour ({@code 0..1000})
     * @param silenceCost physical Aur to hush an active rumour on this board ({@code 1..10000}), or empty when disabled
     * @param ttl active lifetime of a posted/spread rumour ({@code PT1H..PT168H})
     * @param maxLength maximum sanitized body length ({@code 40..240})
     * @param postCooldown per-player per-circuit posting cooldown ({@code PT0S..PT24H})
     * @param maxActivePerPlayer maximum active rumours per player per {@code (circuit, anchor_key)} ({@code 1..5})
     * @param maxActivePerBoard maximum active rumours per {@code (circuit, anchor_key)} before oldest rotates ({@code 1..50})
     * @param anonymousLabel label shown when a rumour is posted anonymously
     * @param signedTemplate dialogue template for signed original rumours
     * @param anonymousTemplate dialogue template for anonymous original rumours
     * @param spreadTemplate dialogue template for spread rumours
     * @param emptyText line spoken when the board has no active rumours
     */
    public record Circuit(
            Identifier id,
            String label,
            Scope scope,
            int postCost,
            int spreadCost,
            int listenCost,
            OptionalInt silenceCost,
            Duration ttl,
            int maxLength,
            Duration postCooldown,
            int maxActivePerPlayer,
            int maxActivePerBoard,
            String anonymousLabel,
            String signedTemplate,
            String anonymousTemplate,
            String spreadTemplate,
            String emptyText) {

        public Circuit {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(silenceCost, "silenceCost");
            Objects.requireNonNull(ttl, "ttl");
            Objects.requireNonNull(postCooldown, "postCooldown");
            Objects.requireNonNull(anonymousLabel, "anonymousLabel");
            Objects.requireNonNull(signedTemplate, "signedTemplate");
            Objects.requireNonNull(anonymousTemplate, "anonymousTemplate");
            Objects.requireNonNull(spreadTemplate, "spreadTemplate");
            Objects.requireNonNull(emptyText, "emptyText");
        }
    }
}
