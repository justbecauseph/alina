package town.lampas.alina.rumour;

import net.minecraft.server.level.ServerPlayer;
import town.lampas.alina.rumour.network.RumourOpenPayload;
import town.lampas.alina.rumour.network.RumourResultPayload;

/** Seam for sending Tavern Rumour Mill payloads so GameTests can record them without a client connection. */
public interface RumourMessenger {
    boolean canOpen(ServerPlayer player);

    void open(ServerPlayer player, RumourOpenPayload payload);

    void result(ServerPlayer player, RumourResultPayload payload);
}
