package town.lampas.alina.rumour.dialogue;

import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import java.util.Set;
import net.minecraft.resources.Identifier;
import town.lampas.alina.rumour.RumourModule;
import town.lampas.haruhi.dialogue.api.DialogueCondition;
import town.lampas.haruhi.dialogue.api.ParseContext;

/** Haruhi {@link DialogueCondition}s for {@code alina:rumour/has_new} and {@code alina:rumour/has_any}. */
final class RumourConditions {
    private static final String HAS_NEW = "alina:rumour/has_new";
    private static final String HAS_ANY = "alina:rumour/has_any";

    private RumourConditions() {}

    static DataResult<DialogueCondition> hasNew(JsonObject json, ParseContext context) {
        return RumourArgs.parse(context, HAS_NEW, json, Set.of("circuit"), args -> {
            Identifier circuit = args.circuit("circuit");
            return ctx -> RumourModule.service().hasNewUnheard(
                    ctx.player(), circuit, ctx.interlocutor(), ctx.anchor());
        });
    }

    static DataResult<DialogueCondition> hasAny(JsonObject json, ParseContext context) {
        return RumourArgs.parse(context, HAS_ANY, json, Set.of("circuit"), args -> {
            Identifier circuit = args.circuit("circuit");
            return ctx -> RumourModule.service().hasAnyActive(circuit, ctx.interlocutor(), ctx.anchor());
        });
    }
}
