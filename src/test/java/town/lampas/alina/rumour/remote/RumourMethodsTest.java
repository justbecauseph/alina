package town.lampas.alina.rumour.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import town.lampas.alina.content.RumoursContent;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.content.RumoursContent.Scope;
import town.lampas.alina.storage.InMemoryStorage;
import town.lampas.alina.storage.RumourMute;
import town.lampas.alina.storage.RumourStatus;
import town.lampas.alina.storage.StoredRumour;

/** Unit tests for all five {@code alina:rumour/*} JSON-RPC methods and anonymity projection. */
class RumourMethodsTest {
    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final Identifier CARPET = Identifier.parse("lampas:magic_carpet");
    private static final Identifier LOCAL = Identifier.parse("lampas:overworld_local");
    private static final UUID ALICE = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
    private static final UUID BOB = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");

    private InMemoryStorage storage;
    private RumoursContent content;
    private RumourMethods methods;

    @BeforeEach
    void setUp() {
        storage = new InMemoryStorage();
        Circuit carpet = new Circuit(
                CARPET, "The Magic Carpet", Scope.SHARED,
                5, 2, 1, OptionalInt.of(25),
                Duration.ofHours(48), 160, Duration.ofMinutes(30), 1, 15,
                "a hooded regular",
                RumoursContent.DEFAULT_SIGNED_TEMPLATE,
                RumoursContent.DEFAULT_ANONYMOUS_TEMPLATE,
                RumoursContent.DEFAULT_SPREAD_TEMPLATE,
                RumoursContent.DEFAULT_EMPTY_TEXT);
        content = new RumoursContent(RumoursContent.DEFAULT_SETTINGS, Map.of(CARPET, carpet));
        methods = new RumourMethods(
                Runnable::run,
                (id, cascade, actor, reason) -> storage.moderateRumour(id, cascade, actor, reason, NOW),
                (player, actor, duration, reason) -> {
                    RumourMute mute = new RumourMute(player, actor, reason, NOW, duration.map(NOW::plus));
                    return storage.upsertMute(mute).thenApply(ignored -> mute);
                },
                storage::deleteMute,
                storage,
                () -> content,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() {
        storage.close();
    }

    @Test
    void listHidesAnonymousAuthorWhenIncludeAuthorsIsFalseAndExposesWhenTrue() {
        UUID anonId = UUID.randomUUID();
        UUID signedId = UUID.randomUUID();
        storage.insertRumourAndRotate(new StoredRumour(
                anonId, CARPET, "", "The Magic Carpet", ALICE, "Alice", true, "Secret",
                Optional.empty(), 0, RumourStatus.ACTIVE,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                NOW.minusSeconds(60), NOW.plusSeconds(3600)), 15, NOW).join();
        storage.insertRumourAndRotate(new StoredRumour(
                signedId, CARPET, "", "The Magic Carpet", BOB, "Bob", false, "Public",
                Optional.empty(), 0, RumourStatus.ACTIVE,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                NOW.minusSeconds(30), NOW.plusSeconds(3600)), 15, NOW).join();

        JsonObject nonAdminParams = new JsonObject();
        nonAdminParams.addProperty("include_authors", false);
        JsonObject nonAdminRes = methods.list(nonAdminParams);
        assertEquals("ok", nonAdminRes.get("status").getAsString());
        JsonArray rows = nonAdminRes.getAsJsonArray("rumours");
        assertEquals(2, rows.size());
        JsonObject first = rows.get(0).getAsJsonObject(); // signed (newer)
        assertTrue(first.has("author_uuid"));
        JsonObject second = rows.get(1).getAsJsonObject(); // anon (older)
        assertFalse(second.has("author_uuid"));
        assertFalse(second.has("author_name_snapshot"));
        assertEquals("a hooded regular", second.get("anonymous_label").getAsString());

        JsonObject adminParams = new JsonObject();
        adminParams.addProperty("include_authors", true);
        JsonObject adminRes = methods.list(adminParams);
        JsonObject anonAdmin = adminRes.getAsJsonArray("rumours").get(1).getAsJsonObject();
        assertEquals(ALICE.toString(), anonAdmin.get("author_uuid").getAsString());
        assertEquals("Alice", anonAdmin.get("author_name_snapshot").getAsString());
    }

    @Test
    void removeCascadeAndMuteUnmuteMutesWorkEndToEnd() {
        UUID rootId = UUID.randomUUID();
        UUID copyId = UUID.randomUUID();
        storage.insertRumourAndRotate(new StoredRumour(
                rootId, CARPET, "", "The Magic Carpet", ALICE, "Alice", true, "Origin",
                Optional.empty(), 0, RumourStatus.ACTIVE,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                NOW.minusSeconds(60), NOW.plusSeconds(3600)), 15, NOW).join();
        storage.insertRumourAndRotate(new StoredRumour(
                copyId, LOCAL, "npc:1", "The Magic Carpet", BOB, "Bob", false, "Origin",
                Optional.of(rootId), 1, RumourStatus.ACTIVE,
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                NOW.minusSeconds(30), NOW.plusSeconds(3600)), 15, NOW).join();

        JsonObject removeReq = new JsonObject();
        removeReq.addProperty("rumour_id", copyId.toString());
        removeReq.addProperty("cascade", true);
        removeReq.addProperty("reason", "rule breach");
        removeReq.addProperty("actor", "admin-user");
        JsonObject removeRes = methods.remove(removeReq);
        assertEquals("ok", removeRes.get("status").getAsString());
        assertEquals(2, removeRes.get("removed_count").getAsInt());

        JsonObject muteReq = new JsonObject();
        muteReq.addProperty("player_uuid", ALICE.toString());
        muteReq.addProperty("duration_seconds", 3600);
        muteReq.addProperty("reason", "spam");
        muteReq.addProperty("actor", "admin-user");
        JsonObject muteRes = methods.mute(muteReq);
        assertEquals("ok", muteRes.get("status").getAsString());
        assertEquals(ALICE.toString(), muteRes.getAsJsonObject("mute").get("player_uuid").getAsString());

        JsonObject mutesRes = methods.mutes(new JsonObject());
        assertEquals("ok", mutesRes.get("status").getAsString());
        assertEquals(1, mutesRes.getAsJsonArray("mutes").size());

        JsonObject unmuteReq = new JsonObject();
        unmuteReq.addProperty("player_uuid", ALICE.toString());
        JsonObject unmuteRes = methods.unmute(unmuteReq);
        assertEquals("ok", unmuteRes.get("status").getAsString());
        assertTrue(unmuteRes.get("removed").getAsBoolean());
        assertEquals(0, methods.mutes(new JsonObject()).getAsJsonArray("mutes").size());

        JsonObject badStatus = new JsonObject();
        badStatus.addProperty("status", "BOGUS");
        assertEquals("invalid", methods.list(badStatus).get("status").getAsString());

        JsonObject badRemove = new JsonObject();
        badRemove.addProperty("rumour_id", "not-a-uuid");
        assertEquals("invalid", methods.remove(badRemove).get("status").getAsString());
    }
}
