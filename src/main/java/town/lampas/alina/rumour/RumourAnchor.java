package town.lampas.alina.rumour;

import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.content.RumoursContent.Scope;
import town.lampas.haruhi.dialogue.api.DialogueAnchor;

/**
 * Resolves a board's {@code anchor_key} and human-readable {@code origin_label} from a circuit's scope and the
 * conversation's interlocutor or block anchor (RUMOUR-MILL-PLAN §3.2).
 */
public final class RumourAnchor {

    /** Optional hook to resolve a town/district label at a local anchor (e.g. from Yggdrasil). */
    @FunctionalInterface
    public interface OriginLabelResolver {
        Optional<String> resolve(Circuit circuit, Optional<Entity> interlocutor, Optional<DialogueAnchor> anchor);
    }

    public static final OriginLabelResolver DEFAULT_ORIGIN_RESOLVER = (circuit, interlocutor, anchor) -> Optional.empty();

    private RumourAnchor() {}

    /**
     * Computes the PostgreSQL {@code anchor_key} for a board:
     * <ul>
     *   <li>{@link Scope#SHARED}: {@code ""} (empty string)</li>
     *   <li>{@link Scope#LOCAL} with entity interlocutor: {@code "npc:<entity_uuid>"}</li>
     *   <li>{@link Scope#LOCAL} with block anchor: {@code "block:<dimension>:<x>,<y>,<z>"}</li>
     *   <li>{@link Scope#LOCAL} with neither (e.g. command open): {@code ""}</li>
     * </ul>
     */
    public static String anchorKey(Scope scope, Optional<Entity> interlocutor, Optional<DialogueAnchor> anchor) {
        Objects.requireNonNull(scope, "scope");
        if (scope == Scope.SHARED) {
            return "";
        }
        if (interlocutor.isPresent()) {
            return "npc:" + interlocutor.get().getUUID();
        }
        if (anchor.isPresent()) {
            DialogueAnchor loc = anchor.get();
            BlockPos pos = BlockPos.containing(loc.position());
            return "block:" + loc.dimension().identifier() + ":" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
        }
        return "";
    }

    /**
     * Resolves the human-readable {@code origin_label} stored on a new or spread rumour.
     * Shared circuits use {@link Circuit#label()}. Local circuits consult {@code resolver} first (for town/district
     * names) and fall back to {@code "<circuit.label()> (<x>, <z>)"} when position coordinates are known.
     */
    public static String originLabel(
            Circuit circuit,
            Optional<Entity> interlocutor,
            Optional<DialogueAnchor> anchor,
            OriginLabelResolver resolver) {
        Objects.requireNonNull(circuit, "circuit");
        if (circuit.scope() == Scope.SHARED) {
            return circuit.label();
        }
        Optional<String> resolved = resolver.resolve(circuit, interlocutor, anchor)
                .map(RumourSanitizer::cleanSingleLine)
                .filter(text -> !text.isEmpty());
        if (resolved.isPresent()) {
            return resolved.get();
        }
        if (interlocutor.isPresent()) {
            BlockPos pos = interlocutor.get().blockPosition();
            return circuit.label() + " (" + pos.getX() + ", " + pos.getZ() + ")";
        }
        if (anchor.isPresent()) {
            BlockPos pos = BlockPos.containing(anchor.get().position());
            return circuit.label() + " (" + pos.getX() + ", " + pos.getZ() + ")";
        }
        return circuit.label();
    }
}
