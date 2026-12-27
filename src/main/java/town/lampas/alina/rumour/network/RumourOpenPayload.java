package town.lampas.alina.rumour.network;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import town.lampas.alina.Alina;

/**
 * Server to client: opens {@code LeaveRumourScreen} for one circuit/board session.
 */
public record RumourOpenPayload(
        int sessionId,
        Identifier circuitId,
        String circuitLabel,
        int postCost,
        int spreadCost,
        int maxLength,
        String anonymousLabel,
        String resolvedPlayerName,
        long carriedAur,
        long cooldownRemainingSeconds,
        int activeCount,
        int maxActivePerPlayer,
        Optional<String> mutedReason,
        List<RememberedRumourView> rememberedRumours,
        Optional<Identifier> thenGraph) implements CustomPacketPayload {

    public static final int MAX_REMEMBERED_WIRE = 20;
    private static final int MAX_TEXT = 256;

    public static final Type<RumourOpenPayload> TYPE = new Type<>(Alina.id("rumour_open"));

    private static final StreamCodec<RegistryFriendlyByteBuf, Optional<String>> OPTIONAL_REASON =
            ByteBufCodecs.optional(ByteBufCodecs.stringUtf8(MAX_TEXT));
    private static final StreamCodec<RegistryFriendlyByteBuf, List<RememberedRumourView>> REMEMBERED_LIST =
            RememberedRumourView.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_REMEMBERED_WIRE));
    private static final StreamCodec<RegistryFriendlyByteBuf, Optional<Identifier>> OPTIONAL_ID =
            ByteBufCodecs.optional(Identifier.STREAM_CODEC);

    public static final StreamCodec<RegistryFriendlyByteBuf, RumourOpenPayload> STREAM_CODEC = StreamCodec.of(
            (buf, payload) -> {
                ByteBufCodecs.VAR_INT.encode(buf, payload.sessionId);
                Identifier.STREAM_CODEC.encode(buf, payload.circuitId);
                ByteBufCodecs.stringUtf8(MAX_TEXT).encode(buf, payload.circuitLabel);
                ByteBufCodecs.VAR_INT.encode(buf, payload.postCost);
                ByteBufCodecs.VAR_INT.encode(buf, payload.spreadCost);
                ByteBufCodecs.VAR_INT.encode(buf, payload.maxLength);
                ByteBufCodecs.stringUtf8(MAX_TEXT).encode(buf, payload.anonymousLabel);
                ByteBufCodecs.stringUtf8(MAX_TEXT).encode(buf, payload.resolvedPlayerName);
                ByteBufCodecs.VAR_LONG.encode(buf, payload.carriedAur);
                ByteBufCodecs.VAR_LONG.encode(buf, payload.cooldownRemainingSeconds);
                ByteBufCodecs.VAR_INT.encode(buf, payload.activeCount);
                ByteBufCodecs.VAR_INT.encode(buf, payload.maxActivePerPlayer);
                OPTIONAL_REASON.encode(buf, payload.mutedReason);
                REMEMBERED_LIST.encode(buf, payload.rememberedRumours);
                OPTIONAL_ID.encode(buf, payload.thenGraph);
            },
            buf -> new RumourOpenPayload(
                    ByteBufCodecs.VAR_INT.decode(buf),
                    Identifier.STREAM_CODEC.decode(buf),
                    ByteBufCodecs.stringUtf8(MAX_TEXT).decode(buf),
                    ByteBufCodecs.VAR_INT.decode(buf),
                    ByteBufCodecs.VAR_INT.decode(buf),
                    ByteBufCodecs.VAR_INT.decode(buf),
                    ByteBufCodecs.stringUtf8(MAX_TEXT).decode(buf),
                    ByteBufCodecs.stringUtf8(MAX_TEXT).decode(buf),
                    ByteBufCodecs.VAR_LONG.decode(buf),
                    ByteBufCodecs.VAR_LONG.decode(buf),
                    ByteBufCodecs.VAR_INT.decode(buf),
                    ByteBufCodecs.VAR_INT.decode(buf),
                    OPTIONAL_REASON.decode(buf),
                    REMEMBERED_LIST.decode(buf),
                    OPTIONAL_ID.decode(buf)));

    public RumourOpenPayload {
        Objects.requireNonNull(circuitId, "circuitId");
        Objects.requireNonNull(circuitLabel, "circuitLabel");
        Objects.requireNonNull(anonymousLabel, "anonymousLabel");
        Objects.requireNonNull(resolvedPlayerName, "resolvedPlayerName");
        Objects.requireNonNull(mutedReason, "mutedReason");
        Objects.requireNonNull(rememberedRumours, "rememberedRumours");
        Objects.requireNonNull(thenGraph, "thenGraph");
        if (rememberedRumours.size() > MAX_REMEMBERED_WIRE) {
            throw new IllegalArgumentException(
                    "rememberedRumours cannot exceed " + MAX_REMEMBERED_WIRE + ", was " + rememberedRumours.size());
        }
        rememberedRumours = List.copyOf(rememberedRumours);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
