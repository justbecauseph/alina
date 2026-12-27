package town.lampas.alina.rumour.dialogue;

import town.lampas.alina.Alina;
import town.lampas.haruhi.dialogue.api.DialogueRegistries;

/** Registers Alina's rumour Haruhi text provider, choice provider, action, and conditions. */
public final class RumourDialogue {
    private RumourDialogue() {}

    public static void init() {
        DialogueRegistries.registerTextProvider(Alina.id("rumour/speak"), RumourTextProviders::speak);
        DialogueRegistries.registerProvider(Alina.id("rumour/choices"), RumourChoiceProviders::choices);
        DialogueRegistries.registerAction(Alina.id("rumour/open_post"), RumourActions::openPost);
        DialogueRegistries.registerCondition(Alina.id("rumour/has_new"), RumourConditions::hasNew);
        DialogueRegistries.registerCondition(Alina.id("rumour/has_any"), RumourConditions::hasAny);
    }
}
