package town.lampas.alina.rumour;

import java.time.Duration;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.storage.StoredRumour;

/**
 * Player-facing translatable text with English fallbacks for the Tavern Rumour Mill, plus single-pass literal template
 * rendering for player-authored rumours (never parsed as selector/command JSON).
 */
public final class RumourText {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(speaker|anon|origin|text)}");

    private RumourText() {}

    /**
     * Renders one rumour using the circuit's template in a single pass and returns a literal {@link Component}.
     * Player-authored strings are never expanded recursively and never parsed as Minecraft JSON components.
     */
    public static Component renderRumour(Circuit circuit, StoredRumour rumour) {
        Objects.requireNonNull(circuit, "circuit");
        Objects.requireNonNull(rumour, "rumour");
        String template;
        if (rumour.hopCount() > 0) {
            template = circuit.spreadTemplate();
        } else if (rumour.anonymous()) {
            template = circuit.anonymousTemplate();
        } else {
            template = circuit.signedTemplate();
        }
        String anon = circuit.anonymousLabel();
        String speaker = rumour.anonymous() ? anon : rumour.authorNameSnapshot();
        String origin = rumour.originLabel();
        String body = rumour.body();

        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder(template.length() + body.length());
        while (matcher.find()) {
            String replacement = switch (matcher.group(1)) {
                case "speaker" -> speaker;
                case "anon" -> anon;
                case "origin" -> origin;
                case "text" -> body;
                default -> matcher.group(0);
            };
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return Component.literal(sb.toString());
    }

    public static Component loading() {
        return Component.translatableWithFallback("alina.rumour.loading", "Your rumour ledger is still loading.");
    }

    public static Component unknownCircuit() {
        return Component.translatableWithFallback("alina.rumour.unknown_circuit", "Nobody here is trading rumours.");
    }

    public static Component cannotOpen() {
        return Component.translatableWithFallback(
                "alina.rumour.cannot_open", "Leaving a rumour requires the Alina mod on your client.");
    }

    public static Component closed() {
        return Component.translatableWithFallback("alina.rumour.closed", "That conversation has ended.");
    }

    public static Component busy() {
        return Component.translatableWithFallback(
                "alina.rumour.busy", "Give me a moment to finish counting your coin.");
    }

    public static Component cannotAfford(int cost) {
        return Component.translatableWithFallback(
                "alina.rumour.cannot_afford", "You need %s Aur for that.", cost);
    }

    public static Component noRoom() {
        return Component.translatableWithFallback(
                "alina.rumour.no_room", "Make room in your inventory for change before paying.");
    }

    public static Component muted(String reason) {
        if (reason == null || reason.isBlank()) {
            return Component.translatableWithFallback(
                    "alina.rumour.muted", "You are muted from leaving or spreading rumours.");
        }
        return Component.translatableWithFallback(
                "alina.rumour.muted_reason", "You are muted from leaving or spreading rumours: %s", reason);
    }

    public static Component cooldown(Duration remaining) {
        return Component.translatableWithFallback(
                "alina.rumour.cooldown",
                "Slow down — you can leave another rumour here in %s.",
                formatDuration(remaining));
    }

    public static Component activeCapReached(int maxActive) {
        return Component.translatableWithFallback(
                "alina.rumour.active_cap",
                "You already have %s active rumour(s) here. Wait for it to fade or be hushed.",
                maxActive);
    }

    public static Component emptyBody() {
        return Component.translatableWithFallback(
                "alina.rumour.empty_body", "Your rumour cannot be blank.");
    }

    public static Component tooLong(int maxLength) {
        return Component.translatableWithFallback(
                "alina.rumour.too_long", "Rumours here can be at most %s characters.", maxLength);
    }

    public static Component notRemembered() {
        return Component.translatableWithFallback(
                "alina.rumour.not_remembered", "You do not remember that rumour anymore.");
    }

    public static Component alreadyOnBoard() {
        return Component.translatableWithFallback(
                "alina.rumour.already_on_board", "That word is already making the rounds here.");
    }

    public static Component rumourGone() {
        return Component.translatableWithFallback(
                "alina.rumour.gone", "That rumour has already faded.");
    }

    public static Component hushDisabled() {
        return Component.translatableWithFallback(
                "alina.rumour.hush_disabled", "Nobody here can be bribed to bury a rumour.");
    }

    public static Component posted() {
        return Component.translatableWithFallback(
                "alina.rumour.posted", "Your whisper is out on the floor.");
    }

    public static Component spread() {
        return Component.translatableWithFallback(
                "alina.rumour.spread", "Word passed along.");
    }

    public static Component remembered() {
        return Component.translatableWithFallback(
                "alina.rumour.remembered", "Committed to memory.");
    }

    public static Component hushed() {
        return Component.translatableWithFallback(
                "alina.rumour.hushed", "Say no more. I never heard a thing.");
    }

    // Dialogue choices

    public static Component choiceHearNew(int cost, int count) {
        if (cost <= 0) {
            return Component.translatableWithFallback(
                    "alina.rumour.choice.hear_new_free", "Hear a new rumour (%s new)", count);
        }
        return Component.translatableWithFallback(
                "alina.rumour.choice.hear_new", "Hear a new rumour (%s Aur · %s new)", cost, count);
    }

    public static Component choiceHearAnother(int cost, int count) {
        if (cost <= 0) {
            return Component.translatableWithFallback(
                    "alina.rumour.choice.hear_another_free", "Hear another new rumour (%s left)", count);
        }
        return Component.translatableWithFallback(
                "alina.rumour.choice.hear_another", "Hear another new rumour (%s Aur · %s left)", cost, count);
    }

    public static Component choiceRevisit(int count) {
        return Component.translatableWithFallback(
                "alina.rumour.choice.revisit", "Revisit heard rumours (%s)", count);
    }

    public static Component choiceNextHeard() {
        return Component.translatableWithFallback(
                "alina.rumour.choice.next_heard", "Next heard rumour");
    }

    public static Component choiceRemember() {
        return Component.translatableWithFallback(
                "alina.rumour.choice.remember", "Remember this");
    }

    public static Component choiceAlreadyRemembered() {
        return Component.translatableWithFallback(
                "alina.rumour.choice.already_remembered", "Remembered");
    }

    public static Component choiceHush(int silenceCost) {
        return Component.translatableWithFallback(
                "alina.rumour.choice.hush", "Hush this rumour (%s Aur)", silenceCost);
    }

    public static Component choiceLeaveOrSpread(int postCost, int spreadCost) {
        if (postCost <= 0 && spreadCost <= 0) {
            return Component.translatableWithFallback(
                    "alina.rumour.choice.leave_free", "Leave or spread a rumour");
        }
        return Component.translatableWithFallback(
                "alina.rumour.choice.leave", "Leave or spread a rumour (%s Aur / %s Aur)", postCost, spreadCost);
    }

    public static Component choiceBack() {
        return Component.translatableWithFallback("alina.rumour.choice.back", "Back");
    }

    public static String formatDuration(Duration duration) {
        long seconds = Math.max(1, duration.toSeconds());
        long hours = seconds / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs = seconds % 60;
        if (hours > 0) {
            return minutes > 0 ? hours + "h " + minutes + "m" : hours + "h";
        }
        if (minutes > 0) {
            return secs > 0 ? minutes + "m " + secs + "s" : minutes + "m";
        }
        return secs + "s";
    }
}
