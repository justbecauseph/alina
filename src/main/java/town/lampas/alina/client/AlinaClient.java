package town.lampas.alina.client;

import net.fabricmc.api.ClientModInitializer;
import town.lampas.alina.client.rumour.RumourClient;
import town.lampas.alina.client.trade.TradeClient;

/**
 * Client entrypoint. Alina's achievements use the vanilla advancement screen; the trade and rumour screens are opened
 * by {@link TradeClient} and {@link RumourClient}, which register their receivers here.
 */
public final class AlinaClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        TradeClient.init();
        RumourClient.init();
    }
}
