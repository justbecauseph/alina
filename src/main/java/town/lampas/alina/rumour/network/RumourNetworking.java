package town.lampas.alina.rumour.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

/**
 * Registers all Tavern Rumour Mill payload codecs on both clientbound and serverbound play channels.
 * Server receivers are registered by {@code RumourModule}; client receivers are registered by {@code RumourClient}.
 */
public final class RumourNetworking {
    private RumourNetworking() {}

    public static void registerPayloadTypes() {
        PayloadTypeRegistry.clientboundPlay().register(RumourOpenPayload.TYPE, RumourOpenPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RumourResultPayload.TYPE, RumourResultPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RumourPostPayload.TYPE, RumourPostPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RumourSpreadPayload.TYPE, RumourSpreadPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RumourClosePayload.TYPE, RumourClosePayload.STREAM_CODEC);
    }
}
