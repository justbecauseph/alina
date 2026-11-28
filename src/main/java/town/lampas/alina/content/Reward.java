package town.lampas.alina.content;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/**
 * What a turn-in, achievement or tier grants: a loot table rolled once with the settlement operation's seed, then the
 * fixed {@code items}, and reputation and experience points. Every part is optional; a reward with none of them is
 * {@link #NONE}.
 *
 * <p>The fixed stacks are delivered after the stacks the loot table rolls. The experience is points, not levels.
 *
 * @param lootTable the loot table rolled once with the operation's seed, if the reward has one
 * @param reputation the reputation change, 0 or more
 * @param items fixed item stacks, delivered after the rolled stacks. Each is copied on the way in and on the way out.
 * @param experience the experience points given on delivery, 0 or more
 */
public record Reward(Optional<Identifier> lootTable, int reputation, List<ItemStack> items, int experience) {
    public static final Reward NONE = new Reward(Optional.empty(), 0);

    /** A reward with a loot table or reputation and no fixed items or experience. */
    public Reward(Optional<Identifier> lootTable, int reputation) {
        this(lootTable, reputation, List.of(), 0);
    }

    public Reward {
        items = items.stream().map(stack -> stack.copy()).toList();
    }

    /** Copies, so a caller cannot change the reward. */
    @Override
    public List<ItemStack> items() {
        return items.stream().map(stack -> stack.copy()).toList();
    }

    /** Stacks compare by item, count and components, since {@link ItemStack} itself compares by identity. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Reward that && lootTable.equals(that.lootTable) && reputation == that.reputation
                && experience == that.experience && ItemStack.listMatches(items, that.items);
    }

    @Override
    public int hashCode() {
        return Objects.hash(lootTable, reputation, experience, ItemStack.hashStackList(items));
    }

    /** Whether the reward grants nothing: no loot table, no reputation, no items and no experience. */
    public boolean isEmpty() {
        return lootTable.isEmpty() && reputation == 0 && items.isEmpty() && experience == 0;
    }
}
