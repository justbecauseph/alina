package town.lampas.alina.rumour.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import town.lampas.alina.TestBootstrap;

class RumourPayloadsTest {
    private static RegistryAccess registries;

    @BeforeAll
    static void boot() {
        TestBootstrap.boot();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    private static <T> T roundTrip(StreamCodec<? super RegistryFriendlyByteBuf, T> codec, T value) {
        RegistryFriendlyByteBuf out = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        codec.encode(out, value);
        byte[] bytes = new byte[out.readableBytes()];
        out.readBytes(bytes);

        T read = codec.decode(new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), registries));

        RegistryFriendlyByteBuf again = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        codec.encode(again, read);
        byte[] bytesAgain = new byte[again.readableBytes()];
        again.readBytes(bytesAgain);
        assertArrayEquals(bytes, bytesAgain);
        return read;
    }

    @Test
    void rumourOpenPayloadRoundTrips() {
        UUID r1 = UUID.randomUUID();
        RumourOpenPayload sent = new RumourOpenPayload(
                4,
                Identifier.parse("lampas:magic_carpet"),
                "The Magic Carpet",
                5,
                2,
                160,
                "a hooded regular",
                "Alice",
                42L,
                120L,
                0,
                1,
                Optional.of("spamming"),
                List.of(new RememberedRumourView(r1, "A secret in the deep", "Brushland Keep", 1, 86400L)),
                Optional.of(Identifier.parse("lampas:guild/receptionist")));

        RumourOpenPayload read = roundTrip(RumourOpenPayload.STREAM_CODEC, sent);
        assertEquals(sent, read);
    }

    @Test
    void rumourPostSpreadResultAndCloseRoundTrip() {
        RumourPostPayload post = new RumourPostPayload(1, "Something wicked approaches", true);
        assertEquals(post, roundTrip(RumourPostPayload.STREAM_CODEC, post));

        RumourSpreadPayload spread = new RumourSpreadPayload(2, UUID.randomUUID(), false);
        assertEquals(spread, roundTrip(RumourSpreadPayload.STREAM_CODEC, spread));

        RumourResultPayload result = new RumourResultPayload(3, true, Component.literal("Posted."), true);
        RumourResultPayload readResult = roundTrip(RumourResultPayload.STREAM_CODEC, result);
        assertEquals(3, readResult.sessionId());
        assertEquals(true, readResult.accepted());
        assertEquals("Posted.", readResult.message().getString());
        assertEquals(true, readResult.closeScreen());

        RumourClosePayload close = new RumourClosePayload(5);
        assertEquals(close, roundTrip(RumourClosePayload.STREAM_CODEC, close));
    }

    @Test
    void postPayloadEnforcesWireBodyLimit() {
        assertThrows(IllegalArgumentException.class,
                () -> new RumourPostPayload(1, "x".repeat(RumourPostPayload.MAX_WIRE_BODY_LENGTH + 1), false));
    }
}
