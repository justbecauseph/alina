package town.lampas.alina.rumour;

import java.util.Objects;
import java.util.Optional;
import net.minecraft.network.chat.Component;

/** The outcome of a rumour post, spread, listen, or hush request. */
public record RumourOutcome(boolean accepted, Component message, Optional<RumourRefusal> refusal) {
    public RumourOutcome {
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(refusal, "refusal");
    }

    public static RumourOutcome ok(Component message) {
        return new RumourOutcome(true, message, Optional.empty());
    }

    public static RumourOutcome refused(RumourRefusal refusal) {
        return new RumourOutcome(false, refusal.message(), Optional.of(refusal));
    }
}
