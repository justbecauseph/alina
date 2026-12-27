package town.lampas.alina.rumour.network;

import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import town.lampas.alina.Alina;

/**
 * Client to server: spread one of the player's remembered rumours onto the open session's board.
 */
public record RumourSpreadPayload(int sessionId, UUID sourceRumourId, boolean anonymous) implements CustomPacketPayload {
    public static final Type<RumourSpreadPayload> TYPE = new Type<>(Alina.id("rumour_spread"));
    public static final StreamCodec<RegistryFriendlyByteBuf, RumourSpreadPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RumourSpreadPayload::sessionId,
            UUIDUtil.STREAM_CODEC, RumourSpreadPayload::sourceRumourId,
            ByteBufCodecs.BOOL, RumourSpreadPayload::anonymous,
            RumourSpreadPayload::new);

    public RumourSpreadPayload {
        Objects.requireNonNull(sourceRumourId, "sourceRumourId");
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
