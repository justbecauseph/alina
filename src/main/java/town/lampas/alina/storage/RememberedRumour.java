package town.lampas.alina.storage;

import java.time.Instant;
import java.util.Objects;

/** One remembered rumour entry from {@code alina.rumour_memory} joined with its {@link StoredRumour}. */
public record RememberedRumour(StoredRumour rumour, Instant rememberedAt) {
    public RememberedRumour {
        Objects.requireNonNull(rumour, "rumour");
        Objects.requireNonNull(rememberedAt, "rememberedAt");
    }
}
