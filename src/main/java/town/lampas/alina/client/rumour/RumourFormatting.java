package town.lampas.alina.client.rumour;

import java.util.Optional;
import town.lampas.alina.rumour.RumourSanitizer;

/**
 * Pure client-side validation and display helpers for {@link LeaveRumourScreen}. Contains no
 * {@code net.minecraft.client.*} references so it is directly unit-tested.
 */
final class RumourFormatting {
    private RumourFormatting() {}

    static String cleanedBody(String raw) {
        return RumourSanitizer.cleanSingleLine(raw);
    }

    static boolean hasFormattingCodes(String raw) {
        return RumourSanitizer.containsFormatting(raw);
    }

    static boolean isBlocked(
            Optional<String> mutedReason, long cooldownRemainingSeconds, int activeCount, int maxActivePerPlayer) {
        return mutedReason.isPresent()
                || cooldownRemainingSeconds > 0
                || activeCount >= maxActivePerPlayer;
    }

    static boolean canWhisper(
            String raw,
            int maxLength,
            boolean blocked,
            boolean awaitingResult,
            long carriedAur,
            int postCost) {
        if (blocked || awaitingResult || carriedAur < postCost) {
            return false;
        }
        String cleaned = cleanedBody(raw);
        return !cleaned.isEmpty() && cleaned.length() <= maxLength;
    }

    static boolean canSpread(
            boolean hasSelection,
            boolean blocked,
            boolean awaitingResult,
            long carriedAur,
            int spreadCost) {
        return hasSelection && !blocked && !awaitingResult && carriedAur >= spreadCost;
    }

    /** Formats remaining TTL or cooldown seconds into a compact human string (e.g. {@code 47h 30m}, {@code 12m}, {@code 45s}). */
    static String formatDurationSeconds(long totalSeconds) {
        long clamped = Math.max(0L, totalSeconds);
        long hours = clamped / 3600L;
        long minutes = (clamped % 3600L) / 60L;
        long seconds = clamped % 60L;
        if (hours > 0) {
            return minutes > 0 ? hours + "h " + minutes + "m" : hours + "h";
        }
        if (minutes > 0) {
            return seconds > 0 ? minutes + "m " + seconds + "s" : minutes + "m";
        }
        return seconds + "s";
    }
}
