package town.lampas.alina.storage;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.resources.Identifier;

/**
 * Per-player rumour state loaded once on join in a consistent snapshot: unexpired heard rumour ids, unexpired
 * non-moderated remembered rumours (newest remembered first), and the player's latest post/spread timestamp per circuit
 * within the maximum cooldown window.
 */
public record PlayerRumourState(
        UUID playerUuid,
        Set<UUID> heardRumourIds,
        List<RememberedRumour> remembered,
        Map<Identifier, Instant> lastPostByCircuit) {

    public PlayerRumourState {
        Objects.requireNonNull(playerUuid, "playerUuid");
        heardRumourIds = Set.copyOf(heardRumourIds);
        remembered = List.copyOf(remembered);
        lastPostByCircuit = Map.copyOf(lastPostByCircuit);
    }
}
