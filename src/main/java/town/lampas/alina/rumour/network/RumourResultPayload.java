package town.lampas.alina.rumour.network;

import java.util.Objects;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import town.lampas.alina.Alina;

/**
 * Server to client: outcome of a rumour post or spread submission.
 *
 * @param sessionId the session id this result belongs to
 * @param accepted whether the rumour was accepted and settled
 * @param message player-facing feedback message
 * @param closeScreen whether the client should close {@code LeaveRumourScreen} (true on accepted or expired session)
 */
public record RumourResultPayload(
        int sessionId,
        boolean accepted,
        Component message,
        boolean closeScreen) implements CustomPacketPayload {

    public static final Type<RumourResultPayload> TYPE = new Type<>(Alina.id("rumour_result"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RumourResultPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RumourResultPayload::sessionId,
            ByteBufCodecs.BOOL, RumourResultPayload::accepted,
            ComponentSerialization.STREAM_CODEC, RumourResultPayload::message,
            ByteBufCodecs.BOOL, RumourResultPayload::closeScreen,
            RumourResultPayload::new);

    public RumourResultPayload {
        Objects.requireNonNull(message, "message");
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
