package town.lampas.alina.rumour.network;

import java.util.Objects;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import town.lampas.alina.Alina;

/**
 * Client to server: whisper a new rumour on the open session's board.
 */
public record RumourPostPayload(int sessionId, String body, boolean anonymous) implements CustomPacketPayload {
    public static final int MAX_WIRE_BODY_LENGTH = 512;

    public static final Type<RumourPostPayload> TYPE = new Type<>(Alina.id("rumour_post"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RumourPostPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RumourPostPayload::sessionId,
            ByteBufCodecs.stringUtf8(MAX_WIRE_BODY_LENGTH), RumourPostPayload::body,
            ByteBufCodecs.BOOL, RumourPostPayload::anonymous,
            RumourPostPayload::new);

    public RumourPostPayload {
        Objects.requireNonNull(body, "body");
        if (body.length() > MAX_WIRE_BODY_LENGTH) {
            throw new IllegalArgumentException(
                    "body length exceeds wire cap " + MAX_WIRE_BODY_LENGTH + ", was " + body.length());
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
