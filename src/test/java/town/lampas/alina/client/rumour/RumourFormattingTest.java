package town.lampas.alina.client.rumour;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class RumourFormattingTest {

    @Test
    void detectsAndStripsFormattingCodes() {
        assertTrue(RumourFormatting.hasFormattingCodes("&6Gold &lbold text"));
        assertTrue(RumourFormatting.hasFormattingCodes("§cRed §#ff00aa hex"));
        assertEquals("Gold bold text", RumourFormatting.cleanedBody("&6Gold &lbold text"));
        assertFalse(RumourFormatting.hasFormattingCodes("Plain rumour about north gate"));
    }

    @Test
    void blocksWhenMutedCooldownOrAtCap() {
        assertTrue(RumourFormatting.isBlocked(Optional.of("spam"), 0, 0, 1));
        assertTrue(RumourFormatting.isBlocked(Optional.empty(), 120, 0, 1));
        assertTrue(RumourFormatting.isBlocked(Optional.empty(), 0, 1, 1));
        assertFalse(RumourFormatting.isBlocked(Optional.empty(), 0, 0, 1));
    }

    @Test
    void whisperReadinessChecksCleanedLengthCostAndBlock() {
        assertTrue(RumourFormatting.canWhisper("Fresh word from the bridge", 160, false, false, 5, 5));
        assertFalse(RumourFormatting.canWhisper("   &6&l   ", 160, false, false, 10, 5));
        assertFalse(RumourFormatting.canWhisper("a".repeat(161), 160, false, false, 10, 5));
        assertTrue(RumourFormatting.canWhisper("&6" + "a".repeat(160), 160, false, false, 10, 5));
        assertFalse(RumourFormatting.canWhisper("Hello", 160, false, false, 4, 5));
        assertFalse(RumourFormatting.canWhisper("Hello", 160, true, false, 10, 5));
        assertFalse(RumourFormatting.canWhisper("Hello", 160, false, true, 10, 5));
    }

    @Test
    void spreadReadinessChecksSelectionCostAndBlock() {
        assertTrue(RumourFormatting.canSpread(true, false, false, 2, 2));
        assertFalse(RumourFormatting.canSpread(false, false, false, 10, 2));
        assertFalse(RumourFormatting.canSpread(true, false, false, 1, 2));
        assertFalse(RumourFormatting.canSpread(true, true, false, 10, 2));
        assertFalse(RumourFormatting.canSpread(true, false, true, 10, 2));
    }

    @Test
    void formatsDurationsCompactly() {
        assertEquals("0s", RumourFormatting.formatDurationSeconds(0));
        assertEquals("45s", RumourFormatting.formatDurationSeconds(45));
        assertEquals("30m", RumourFormatting.formatDurationSeconds(1800));
        assertEquals("1m 5s", RumourFormatting.formatDurationSeconds(65));
        assertEquals("48h", RumourFormatting.formatDurationSeconds(48 * 3600L));
        assertEquals("2h 15m", RumourFormatting.formatDurationSeconds(2 * 3600L + 15 * 60L));
    }
}
