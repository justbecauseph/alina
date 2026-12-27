package town.lampas.alina.rumour;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import town.lampas.alina.Alina;
import town.lampas.alina.api.AlinaServices;
import town.lampas.alina.content.AlinaContent;
import town.lampas.alina.content.TradeContent.Denomination;
import town.lampas.alina.rumour.command.RumourCommands;
import town.lampas.alina.rumour.dialogue.RumourDialogue;
import town.lampas.alina.rumour.network.RumourClosePayload;
import town.lampas.alina.rumour.network.RumourNetworking;
import town.lampas.alina.rumour.network.RumourPostPayload;
import town.lampas.alina.rumour.network.RumourSpreadPayload;
import town.lampas.alina.rumour.remote.RumourMethods;
import town.lampas.alina.rumour.remote.RumourRpc;
import town.lampas.alina.settlement.SettlementModule;
import town.lampas.haruhi.api.HaruhiServices;

/**
 * Owned by the rumour component. Registers payloads, server receivers, Haruhi dialogue hooks, {@code /alina rumour}
 * commands, and {@code alina:rumour/*} Management Protocol RPCs during {@code onInitialize}, and manages the
 * {@link RumourService} lifecycle across server events.
 */
public final class RumourModule {
    private static final long TICK_ERROR_LOG_TICKS = 100;
    private static final Identifier ELANDRIAN_AUR = Identifier.fromNamespaceAndPath("lampas", "elandrian_aur");

    private static volatile RumourService running;
    private static volatile RumourMethods methods;
    private static final AtomicBoolean ACTIVATION_LISTENER = new AtomicBoolean();
    private static long tickCount;
    private static long nextTickErrorLog;

    private RumourModule() {}

    public static void init() {
        RumourNetworking.registerPayloadTypes();
        registerReceivers();
        RumourDialogue.init();
        RumourCommands.init();
        RumourRpc.register(() -> methods);

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            running = new RumourService(
                    server,
                    AlinaServices.rumourStorage(),
                    SettlementModule.service(),
                    AlinaContent::rumours,
                    RumourModule::resolveCurrency,
                    () -> HaruhiServices.content().activeRevisionId().orElse(0L),
                    Clock.systemUTC(),
                    () -> server.getPlayerList().getPlayers(),
                    new NetworkRumourMessenger(),
                    RumourAnchor.DEFAULT_ORIGIN_RESOLVER);
            methods = new RumourMethods(
                    server, running, AlinaServices.rumourStorage(), AlinaContent::rumours, Clock.systemUTC());
            if (ACTIVATION_LISTENER.compareAndSet(false, true)) {
                HaruhiServices.content().addActivationListener(bundle -> {
                    RumourService service = running;
                    if (service != null) {
                        service.contentActivated();
                    }
                });
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            RumourService service = running;
            if (service != null) {
                tickCount++;
                try {
                    service.tick();
                } catch (RuntimeException failure) {
                    if (tickCount >= nextTickErrorLog) {
                        Alina.LOGGER.error("Alina rumour tick failed; the server carries on", failure);
                        nextTickErrorLog = tickCount + TICK_ERROR_LOG_TICKS;
                    }
                }
            }
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            RumourService service = running;
            if (service != null) {
                service.join(handler.getPlayer());
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            RumourService service = running;
            if (service != null) {
                service.leave(handler.getPlayer());
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            RumourService service = running;
            if (service != null) {
                service.stop();
            }
        });

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            methods = null;
            running = null;
            RumourAuthorNames.clearServerCache();
        });
    }

    /** The running server's rumour service. Throws before the server has started. */
    public static RumourService service() {
        RumourService service = running;
        if (service == null) {
            throw new IllegalStateException("Alina rumour service is not running; the server has not started");
        }
        return service;
    }

    private static void registerReceivers() {
        ServerPlayNetworking.registerGlobalReceiver(RumourPostPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            onServer(context.server(), () -> service().post(player, payload.sessionId(), payload.body(), payload.anonymous()));
        });
        ServerPlayNetworking.registerGlobalReceiver(RumourSpreadPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            onServer(context.server(), () -> service().spread(
                    player, payload.sessionId(), payload.sourceRumourId(), payload.anonymous()));
        });
        ServerPlayNetworking.registerGlobalReceiver(RumourClosePayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            onServer(context.server(), () -> service().closeScreen(player, payload.sessionId()));
        });
    }

    /**
     * Resolves physical Aur denominations from {@code alina:trade} when configured, falling back to
     * {@code lampas:elandrian_aur} (value 1) if registered on this server.
     */
    private static List<Denomination> resolveCurrency() {
        List<Denomination> configured = AlinaContent.trade().currency();
        if (!configured.isEmpty()) {
            return configured;
        }
        Optional<Item> aur = BuiltInRegistries.ITEM.getOptional(ELANDRIAN_AUR);
        return aur.map(item -> List.of(new Denomination(item, 1))).orElse(List.of());
    }

    private static void onServer(MinecraftServer server, Runnable task) {
        if (server.isSameThread()) {
            task.run();
        } else {
            server.execute(task);
        }
    }
}
