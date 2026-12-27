package town.lampas.alina.content;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static town.lampas.alina.content.ContentFixtures.rumours;

import java.time.Duration;
import java.util.OptionalInt;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.content.RumoursContent.Scope;

/** Unit tests for {@link RumoursReader} defaults, bounds, and validation rules. */
class RumoursReaderTest {

    static final String EXAMPLE = """
            {
              "settings": {
                "max_remembered_per_player": 5
              },
              "circuits": {
                "lampas:magic_carpet": {
                  "label": "The Magic Carpet",
                  "scope": "shared",
                  "post_cost": 5,
                  "spread_cost": 2,
                  "listen_cost": 1,
                  "silence_cost": 25,
                  "ttl": "PT48H",
                  "max_length": 160,
                  "post_cooldown": "PT30M",
                  "max_active_per_player": 1,
                  "max_active_per_board": 15,
                  "anonymous_label": "a hooded regular",
                  "signed_template": "Word from {speaker}: \\"{text}\\"",
                  "anonymous_template": "Someone whispered ({anon}): \\"{text}\\"",
                  "spread_template": "Word travelled from {origin} via {speaker}: \\"{text}\\"",
                  "empty_text": "Quiet night. Keep your coin — nobody's left a word here lately."
                },
                "lampas:overworld_local": {
                  "label": "Local Guild Post",
                  "scope": "local"
                }
              }
            }
            """;

    @BeforeAll
    static void boot() {
        ContentFixtures.boot();
    }

    @Test
    void parsesExampleAndAppliesLockedHighSignalDefaults() {
        RumoursContent content = rumours(EXAMPLE).orThrow();
        assertEquals(5, content.settings().maxRememberedPerPlayer());
        assertEquals(2, content.circuits().size());

        Circuit magic = content.circuits().get(Identifier.parse("lampas:magic_carpet"));
        assertEquals("The Magic Carpet", magic.label());
        assertEquals(Scope.SHARED, magic.scope());
        assertEquals(5, magic.postCost());
        assertEquals(2, magic.spreadCost());
        assertEquals(1, magic.listenCost());
        assertEquals(OptionalInt.of(25), magic.silenceCost());
        assertEquals(Duration.ofHours(48), magic.ttl());
        assertEquals(160, magic.maxLength());
        assertEquals(Duration.ofMinutes(30), magic.postCooldown());
        assertEquals(1, magic.maxActivePerPlayer());
        assertEquals(15, magic.maxActivePerBoard());
        assertEquals("a hooded regular", magic.anonymousLabel());

        Circuit local = content.circuits().get(Identifier.parse("lampas:overworld_local"));
        assertEquals("Local Guild Post", local.label());
        assertEquals(Scope.LOCAL, local.scope());
        assertEquals(RumoursContent.DEFAULT_POST_COST, local.postCost());
        assertEquals(RumoursContent.DEFAULT_SPREAD_COST, local.spreadCost());
        assertEquals(RumoursContent.DEFAULT_LISTEN_COST, local.listenCost());
        assertEquals(OptionalInt.of(RumoursContent.DEFAULT_SILENCE_COST), local.silenceCost());
        assertEquals(RumoursContent.DEFAULT_TTL, local.ttl());
        assertEquals(RumoursContent.DEFAULT_MAX_LENGTH, local.maxLength());
        assertEquals(RumoursContent.DEFAULT_POST_COOLDOWN, local.postCooldown());
        assertEquals(RumoursContent.DEFAULT_MAX_ACTIVE_PER_PLAYER, local.maxActivePerPlayer());
        assertEquals(RumoursContent.DEFAULT_MAX_ACTIVE_PER_BOARD, local.maxActivePerBoard());
        assertEquals(RumoursContent.DEFAULT_ANONYMOUS_LABEL, local.anonymousLabel());
    }

    @Test
    void explicitNullSilenceCostDisablesPayToHush() {
        RumoursContent content = rumours("""
                {
                  "circuits": {
                    "lampas:quiet": {
                      "label": "Quiet Board",
                      "scope": "shared",
                      "silence_cost": null,
                      "post_cooldown": "PT0S"
                    }
                  }
                }
                """).orThrow();
        Circuit quiet = content.circuits().get(Identifier.parse("lampas:quiet"));
        assertEquals(OptionalInt.empty(), quiet.silenceCost());
        assertEquals(Duration.ZERO, quiet.postCooldown());
    }

    @Test
    void refusesOutOfRangeValuesAndUnknownKeys() {
        assertFalse(rumours("""
                { "circuits": { "lampas:bad": { "label": "X", "scope": "shared", "ttl": "PT30M" } } }
                """).problems().isEmpty());
        assertFalse(rumours("""
                { "circuits": { "lampas:bad": { "label": "X", "scope": "shared", "ttl": "PT169H" } } }
                """).problems().isEmpty());
        assertFalse(rumours("""
                { "circuits": { "lampas:bad": { "label": "X", "scope": "shared", "post_cooldown": "PT25H" } } }
                """).problems().isEmpty());
        assertFalse(rumours("""
                { "circuits": { "lampas:bad": { "label": "X", "scope": "shared", "silence_cost": 0 } } }
                """).problems().isEmpty());
        assertFalse(rumours("""
                { "circuits": { "lampas:bad": { "label": "X", "scope": "shared", "max_length": 39 } } }
                """).problems().isEmpty());
        assertFalse(rumours("""
                { "circuits": { "lampas:bad": { "label": "X", "scope": "shared", "extra": true } } }
                """).problems().isEmpty());
        assertTrue(rumours("{}").problems().isEmpty());
    }
}
