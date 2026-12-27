package town.lampas.alina.rumour;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import town.lampas.alina.content.RumoursContent;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.content.RumoursContent.Scope;
import town.lampas.alina.storage.RumourStatus;
import town.lampas.alina.storage.StoredRumour;

class RumourSanitizerTest {

    @Test
    void stripsLegacyHexBungeeLineBreaksAndControlCharacters() {
        String raw = "  &aHello &#ff00aaWorld\r\n§lfrom §x§1§2§3§4§5§6Maraha\u0000\u202E!  ";
        assertTrue(RumourSanitizer.containsFormatting(raw));
        assertEquals("Hello World from Maraha!", RumourSanitizer.cleanSingleLine(raw));
        assertFalse(RumourSanitizer.containsFormatting("Plain rumour text."));
    }

    @Test
    void enforcesNonBlankAndMaxLength() {
        assertEquals(Optional.empty(), RumourSanitizer.sanitizeBody("   &a§l\r\n  ", 160));
        assertEquals(Optional.of("Short rumour"), RumourSanitizer.sanitizeBody("  Short rumour  ", 160));
        assertEquals(Optional.empty(), RumourSanitizer.sanitizeBody("a".repeat(161), 160));
        assertEquals(Optional.of("a".repeat(160)), RumourSanitizer.sanitizeBody("a".repeat(160), 160));
    }

    @Test
    void stripsFormattingFromPlayerNicknameAndFallsBackWhenEmpty() {
        assertEquals("Lady Viora", RumourSanitizer.sanitizeAuthorName("&#d4af37&lLady §oViora", "viora"));
        assertEquals("viora", RumourSanitizer.sanitizeAuthorName("&a§l   ", "viora"));
    }

    @Test
    void rendersTemplatesInOnePassWithoutExpandingPlayerPlaceholders() {
        Circuit circuit = new Circuit(
                Identifier.parse("lampas:magic_carpet"),
                "The Magic Carpet",
                Scope.SHARED,
                5, 2, 1, OptionalInt.of(25),
                Duration.ofHours(48), 160, Duration.ofMinutes(30), 1, 15,
                "a hooded regular",
                RumoursContent.DEFAULT_SIGNED_TEMPLATE,
                RumoursContent.DEFAULT_ANONYMOUS_TEMPLATE,
                RumoursContent.DEFAULT_SPREAD_TEMPLATE,
                RumoursContent.DEFAULT_EMPTY_TEXT);

        Instant now = Instant.parse("2026-12-27T12:00:00Z");
        StoredRumour signed = new StoredRumour(
                UUID.randomUUID(), circuit.id(), "", "The Magic Carpet",
                UUID.randomUUID(), "Alice", false, "Watch {speaker} $1 @a",
                Optional.empty(), 0, RumourStatus.ACTIVE,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                now, now.plusSeconds(3600));
        Component renderedSigned = RumourText.renderRumour(circuit, signed);
        assertEquals("Word from Alice: \"Watch {speaker} $1 @a\"", renderedSigned.getString());

        StoredRumour anon = new StoredRumour(
                UUID.randomUUID(), circuit.id(), "", "The Magic Carpet",
                UUID.randomUUID(), "Alice", true, "Coins missing",
                Optional.empty(), 0, RumourStatus.ACTIVE,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                now, now.plusSeconds(3600));
        assertEquals("Someone whispered (a hooded regular): \"Coins missing\"",
                RumourText.renderRumour(circuit, anon).getString());

        StoredRumour spread = new StoredRumour(
                UUID.randomUUID(), circuit.id(), "", "Brushland Keep",
                UUID.randomUUID(), "Bob", false, "Gate open",
                Optional.of(signed.id()), 1, RumourStatus.ACTIVE,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                now, now.plusSeconds(3600));
        assertEquals("Word travelled from Brushland Keep via Bob: \"Gate open\"",
                RumourText.renderRumour(circuit, spread).getString());
    }
}
