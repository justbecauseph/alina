package town.lampas.alina.rumour;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Plain-text sanitization for player-authored rumour bodies and author display names.
 *
 * <p>Strips Minecraft legacy formatting codes ({@code &a}, {@code §l}), hex formatting codes ({@code &#RRGGBB},
 * {@code §#RRGGBB}, and Bungee/Spigot {@code §x§R§R§G§G§B§B} / {@code &x&R&R&G&G&B&B}), line breaks ({@code \r},
 * {@code \n}), and ISO/BiDi control characters.
 */
public final class RumourSanitizer {
    private static final Pattern BUNGEE_HEX =
            Pattern.compile("(?i)[&§]x(?:[&§][0-9a-f]){6}");
    private static final Pattern HEX_CODE =
            Pattern.compile("(?i)[&§]#[0-9a-f]{6}");
    private static final Pattern LEGACY_CODE =
            Pattern.compile("(?i)[&§][0-9a-fk-or]");
    private static final Pattern MULTISPACE = Pattern.compile("\\s+");

    private RumourSanitizer() {}

    /** True if {@code raw} contains any Minecraft legacy or hex formatting codes. */
    public static boolean containsFormatting(String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        return BUNGEE_HEX.matcher(raw).find()
                || HEX_CODE.matcher(raw).find()
                || LEGACY_CODE.matcher(raw).find();
    }

    /** Strips Minecraft legacy and hex formatting codes without altering whitespace. */
    public static String stripFormatting(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String step = BUNGEE_HEX.matcher(raw).replaceAll("");
        step = HEX_CODE.matcher(step).replaceAll("");
        return LEGACY_CODE.matcher(step).replaceAll("");
    }

    /**
     * Cleans a rumour body to single-line plain text without enforcing length bounds (for UI previews or validation).
     */
    public static String cleanSingleLine(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String stripped = stripFormatting(raw);
        StringBuilder out = new StringBuilder(stripped.length());
        for (int i = 0; i < stripped.length(); ) {
            int cp = stripped.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r' || cp == '\n' || cp == '\t') {
                out.append(' ');
            } else if (isDisallowedControl(cp)) {
                // drop control and BiDi override characters
            } else {
                out.appendCodePoint(cp);
            }
        }
        return MULTISPACE.matcher(out.toString()).replaceAll(" ").trim();
    }

    /**
     * Sanitizes a rumour body and enforces {@code 1..maxLength}. Returns empty when blank or over {@code maxLength}.
     */
    public static Optional<String> sanitizeBody(String raw, int maxLength) {
        if (maxLength < 1) {
            throw new IllegalArgumentException("maxLength must be at least 1, was " + maxLength);
        }
        String cleaned = cleanSingleLine(raw);
        if (cleaned.isEmpty() || cleaned.length() > maxLength) {
            return Optional.empty();
        }
        return Optional.of(cleaned);
    }

    /**
     * Sanitizes a player's display name / nickname for {@code author_name_snapshot}, falling back to {@code fallback}
     * (e.g. Minecraft username) if the display name becomes empty after stripping formatting codes.
     */
    public static String sanitizeAuthorName(String displayName, String fallback) {
        Objects.requireNonNull(fallback, "fallback");
        String cleaned = cleanSingleLine(displayName);
        if (!cleaned.isEmpty()) {
            return cleaned;
        }
        String cleanFallback = cleanSingleLine(fallback);
        return cleanFallback.isEmpty() ? fallback : cleanFallback;
    }

    private static boolean isDisallowedControl(int cp) {
        if (Character.isISOControl(cp)) {
            return true;
        }
        int type = Character.getType(cp);
        // Strip Unicode format/BiDi control characters (e.g. RLO U+202E, LRO, zero-width overrides)
        return type == Character.FORMAT;
    }
}
