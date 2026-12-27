package town.lampas.alina.rumour;

import java.util.Objects;
import net.minecraft.network.chat.Component;

/** Why a rumour operation was refused, with its player-facing message. */
public record RumourRefusal(Reason reason, Component message) {
    public enum Reason {
        LOADING,
        UNKNOWN_CIRCUIT,
        CANNOT_OPEN,
        CLOSED,
        NO_SESSION,
        BUSY,
        CANNOT_AFFORD,
        NO_ROOM,
        MUTED,
        COOLDOWN,
        ACTIVE_CAP,
        EMPTY_BODY,
        TOO_LONG,
        NOT_REMEMBERED,
        ALREADY_ON_BOARD,
        GONE,
        HUSH_DISABLED
    }

    public RumourRefusal {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(message, "message");
    }
}
