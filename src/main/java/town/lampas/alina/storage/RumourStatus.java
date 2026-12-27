package town.lampas.alina.storage;

/** Lifecycle status of a stored rumour (RUMOUR-MILL-PLAN §5). */
public enum RumourStatus {
    ACTIVE,
    EXPIRED,
    ROTATED,
    SILENCED,
    MODERATED
}
