package town.lampas.alina.rumour.dialogue;

import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import java.util.Set;
import net.minecraft.resources.Identifier;
import town.lampas.alina.rumour.RumourModule;
import town.lampas.haruhi.dialogue.api.ParseContext;
import town.lampas.haruhi.dialogue.api.TextProvider;

/** Haruhi {@link TextProvider} for {@code alina:rumour/speak}. */
final class RumourTextProviders {
    private static final String SPEAK = "alina:rumour/speak";

    private RumourTextProviders() {}

    static DataResult<TextProvider> speak(JsonObject json, ParseContext context) {
        return RumourArgs.parse(context, SPEAK, json, Set.of("circuit"), args -> {
            Identifier circuit = args.circuit("circuit");
            return ctx -> RumourModule.service().speak(ctx.player(), circuit, ctx.interlocutor(), ctx.anchor());
        });
    }
}
