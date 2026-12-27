package town.lampas.alina.rumour.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import town.lampas.alina.Alina;

/**
 * Client to server: player dismissed {@code LeaveRumourScreen}; ends the session and resumes optional {@code then} graph.
 */
public record RumourClosePayload(int sessionId) implements CustomPacketPayload {
    public static final Type<RumourClosePayload> TYPE = new Type<>(Alina.id("rumour_close"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RumourClosePayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RumourClosePayload::sessionId,
            RumourClosePayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
