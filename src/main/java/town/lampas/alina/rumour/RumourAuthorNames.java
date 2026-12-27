package town.lampas.alina.rumour;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import town.lampas.alina.Alina;

/**
 * Resolves a player's clean author name for signed rumours: their Eclipse's Custom Name nickname when that mod is
 * present, otherwise their base account name ({@link ServerPlayer#getName()}).
 *
 * <p>Deliberately never calls {@link ServerPlayer#getDisplayName()}, because display-name decorators (such as
 * PronounDB prefixes {@code [he/him]}, live dots {@code ●}, and social badges) are attached there and must not
 * appear inside rumour attribution.
 */
final class RumourAuthorNames {
    private static final String CUSTOM_NAME_MOD_ID = "eclipsescustomname";
    private static final String MANAGER_CLASS = "xyz.eclipseisoffline.eclipsescustomname.PlayerNameManager";
    private static final String NAME_TYPE_CLASS = "xyz.eclipseisoffline.eclipsescustomname.NameType";

    private static boolean initialised;
    private static boolean disabled;
    private static MethodHandle getPlayerNameManager;
    private static MethodHandle getPlayerName;
    private static Object nicknameType;
    private static MinecraftServer cachedServer;
    private static Object cachedManager;

    private RumourAuthorNames() {}

    static Component nameOf(MinecraftServer server, ServerPlayer player) {
        Component accountName = player.getName();
        if (!initialised) {
            initialise();
        }
        if (disabled) {
            return accountName;
        }
        try {
            Object manager = managerFor(server);
            Object name = getPlayerName.invokeExact(manager, player, nicknameType);
            return name instanceof Component component ? component : accountName;
        } catch (Throwable failure) {
            disable(failure);
            return accountName;
        }
    }

    static void clearServerCache() {
        cachedServer = null;
        cachedManager = null;
    }

    private static Object managerFor(MinecraftServer server) throws Throwable {
        if (server == cachedServer && cachedManager != null) {
            return cachedManager;
        }
        Object manager = getPlayerNameManager.invokeExact(server);
        cachedServer = server;
        cachedManager = manager;
        return manager;
    }

    private static void initialise() {
        initialised = true;
        if (!FabricLoader.getInstance().isModLoaded(CUSTOM_NAME_MOD_ID)) {
            disabled = true;
            return;
        }
        try {
            ClassLoader loader = RumourAuthorNames.class.getClassLoader();
            Class<?> manager = Class.forName(MANAGER_CLASS, true, loader);
            Class<?> nameType = Class.forName(NAME_TYPE_CLASS, true, loader);
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            getPlayerNameManager = lookup.unreflect(manager.getMethod("getPlayerNameManager", MinecraftServer.class))
                    .asType(MethodType.methodType(Object.class, MinecraftServer.class));
            getPlayerName = lookup.unreflect(manager.getMethod("getPlayerName", ServerPlayer.class, nameType))
                    .asType(MethodType.methodType(Object.class, Object.class, ServerPlayer.class, Object.class));
            nicknameType = nameType.getField("NICKNAME").get(null);
        } catch (Throwable failure) {
            disable(failure);
        }
    }

    private static void disable(Throwable failure) {
        if (disabled) {
            return;
        }
        disabled = true;
        clearServerCache();
        Alina.LOGGER.warn(
                "Alina rumour Custom Name lookup unavailable for this session; using account names ({})",
                failure.toString());
    }
}
