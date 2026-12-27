package town.lampas.alina.client.rumour;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import town.lampas.alina.rumour.network.RumourOpenPayload;
import town.lampas.alina.rumour.network.RumourResultPayload;

/**
 * Registers clientbound receivers for the Tavern Rumour Mill payloads. {@link RumourOpenPayload} opens
 * {@link LeaveRumourScreen}; {@link RumourResultPayload} delivers inline feedback or closes the screen cleanly so
 * optional Haruhi {@code then} graphs resume.
 */
public final class RumourClient {
    private RumourClient() {}

    /** Registers the two clientbound receivers. Called once from {@code AlinaClient.onInitializeClient()}. */
    public static void init() {
        ClientPlayNetworking.registerGlobalReceiver(
                RumourOpenPayload.TYPE,
                (payload, context) -> context.client().execute(() -> open(payload)));
        ClientPlayNetworking.registerGlobalReceiver(
                RumourResultPayload.TYPE,
                (payload, context) -> context.client().execute(() -> handleResult(payload)));
    }

    private static void open(RumourOpenPayload payload) {
        Minecraft.getInstance().gui.setScreen(new LeaveRumourScreen(payload));
    }

    private static void handleResult(RumourResultPayload payload) {
        LeaveRumourScreen screen = openScreen(payload.sessionId());
        if (screen != null) {
            screen.showResult(payload);
        } else if (payload.accepted()) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null) {
                minecraft.player.sendSystemMessage(payload.message());
            }
        }
    }

    private static LeaveRumourScreen openScreen(int sessionId) {
        return Minecraft.getInstance().gui.screen() instanceof LeaveRumourScreen screen
                && screen.sessionId() == sessionId
                ? screen
                : null;
    }
}
