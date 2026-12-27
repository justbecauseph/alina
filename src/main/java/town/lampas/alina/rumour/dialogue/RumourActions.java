package town.lampas.alina.rumour.dialogue;

import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import java.util.Optional;
import java.util.Set;
import net.minecraft.resources.Identifier;
import town.lampas.alina.rumour.RumourModule;
import town.lampas.haruhi.dialogue.api.DialogueAction;
import town.lampas.haruhi.dialogue.api.ParseContext;

/** Haruhi {@link DialogueAction} for {@code alina:rumour/open_post}. */
final class RumourActions {
    private static final String OPEN_POST = "alina:rumour/open_post";

    private RumourActions() {}

    static DataResult<DialogueAction> openPost(JsonObject json, ParseContext context) {
        return RumourArgs.parse(context, OPEN_POST, json, Set.of("circuit", "then"), args -> {
            Identifier circuit = args.circuit("circuit");
            Optional<Identifier> then = args.graph("then");
            return ctx -> {
                ctx.end();
                RumourModule.service().openNextTick(ctx.player(), circuit, ctx.interlocutor(), ctx.anchor(), then);
            };
        });
    }
}
