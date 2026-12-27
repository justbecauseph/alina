package town.lampas.alina.rumour;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import town.lampas.alina.rumour.network.RumourOpenPayload;
import town.lampas.alina.rumour.network.RumourResultPayload;

/** Sends rumour payloads over Fabric networking. */
public final class NetworkRumourMessenger implements RumourMessenger {
    @Override
    public boolean canOpen(ServerPlayer player) {
        return ServerPlayNetworking.canSend(player, RumourOpenPayload.TYPE);
    }

    @Override
    public void open(ServerPlayer player, RumourOpenPayload payload) {
        ServerPlayNetworking.send(player, payload);
    }

    @Override
    public void result(ServerPlayer player, RumourResultPayload payload) {
        ServerPlayNetworking.send(player, payload);
    }
}
