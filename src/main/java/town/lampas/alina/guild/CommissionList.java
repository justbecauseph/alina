package town.lampas.alina.guild;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import town.lampas.alina.content.Commission;
import town.lampas.alina.content.GuildContent;
import town.lampas.alina.content.Proof;

/**
 * What {@code /commissions} tells a player away from the Guild: how many commissions are active out of the cap, then
 * each active or settling one by id, with its state and, on the next line, its hint, then the player's reputation.
 * Hovering a commission's line shows its whole {@link GuildText#commissionDetail detail}. Runs on the server thread.
 */
public final class CommissionList {
    private static final Comparator<CommissionView> BY_ID = Comparator.comparing(view -> view.id().toString());

    private CommissionList() {}

    /** The lines to send, in order. A record that has not loaded gives the one loading line. */
    public static List<Component> lines(GuildService service, ServerPlayer player) {
        Optional<GuildView> loaded = service.view(player);
        if (loaded.isEmpty()) {
            return List.of(GuildText.loading());
        }
        GuildView view = loaded.get();
        GuildContent content = service.content();
        List<CommissionView> held = view.commissions().values().stream()
                .filter(commission -> commission.standing() == Standing.ACTIVE
                        || commission.standing() == Standing.SETTLING)
                .sorted(BY_ID)
                .toList();
        List<Component> lines = new ArrayList<>();
        lines.add(GuildText.listHeader(view.activeCount(), content.settings().activeCap()));
        if (held.isEmpty()) {
            lines.add(GuildText.listNone());
        }
        for (CommissionView commission : held) {
            Commission found = content.commissions().get(commission.id());
            Component line = stateLine(service, player, commission, found);
            if (found == null) {
                lines.add(line);
                continue;
            }
            lines.add(line.copy().withStyle(style ->
                    style.withHoverEvent(new HoverEvent.ShowText(GuildText.commissionDetail(found)))));
            lines.add(Component.literal("  ").append(found.hint()).withStyle(ChatFormatting.GRAY));
        }
        lines.add(GuildText.statusReputation(view.reputation()));
        return lines;
    }

    private static Component stateLine(
            GuildService service, ServerPlayer player, CommissionView commission, Commission found) {
        Identifier id = commission.id();
        Component name = found == null ? Component.literal(id.toString()) : found.name();
        if (commission.standing() == Standing.SETTLING) {
            return GuildText.listSettling(name);
        }
        if (service.checkTurnIn(player, id).isEmpty()) {
            return GuildText.listReady(name);
        }
        int count = countOf(found);
        return count > 1 ? GuildText.listProgress(name, commission.progress(), count) : GuildText.listActive(name);
    }

    /** The count of a criterion proof, or 1 for any other proof or a commission the content lacks. */
    public static int countOf(Commission commission) {
        return commission != null && commission.proof() instanceof Proof.Criterion criterion
                ? criterion.criterion().count()
                : 1;
    }
}
