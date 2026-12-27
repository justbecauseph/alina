package town.lampas.alina.rumour.dialogue;

import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import town.lampas.alina.content.RumoursContent.Circuit;
import town.lampas.alina.rumour.RumourModule;
import town.lampas.alina.rumour.RumourOutcome;
import town.lampas.alina.rumour.RumourService;
import town.lampas.alina.rumour.RumourService.DialogueBoardView;
import town.lampas.alina.rumour.RumourText;
import town.lampas.haruhi.dialogue.api.ChoiceProvider;
import town.lampas.haruhi.dialogue.api.DialogueAction;
import town.lampas.haruhi.dialogue.api.DialogueContext;
import town.lampas.haruhi.dialogue.api.ParseContext;
import town.lampas.haruhi.dialogue.api.ProvidedChoice;

/**
 * Haruhi {@link ChoiceProvider} for {@code alina:rumour/choices}. Generates contextual Listen / Revisit / Remember /
 * Hush / Leave or Spread / Back choices for the active board and conversation state.
 */
final class RumourChoiceProviders {
    private static final String CHOICES = "alina:rumour/choices";
    private static final Set<String> ARGS = Set.of("circuit", "rumour_node", "post_then", "back_node");

    private RumourChoiceProviders() {}

    static DataResult<ChoiceProvider> choices(JsonObject json, ParseContext context) {
        return RumourArgs.parse(context, CHOICES, json, ARGS, args -> {
            Identifier circuit = args.circuit("circuit");
            Optional<String> rumourNode = args.node("rumour_node");
            Optional<Identifier> postThen = args.graph("post_then");
            Optional<String> backNode = args.node("back_node");
            return ctx -> buildChoices(ctx, circuit, rumourNode, postThen, backNode);
        });
    }

    private static List<ProvidedChoice> buildChoices(
            DialogueContext ctx,
            Identifier circuitId,
            Optional<String> rumourNode,
            Optional<Identifier> postThen,
            Optional<String> backNode) {
        RumourService service = RumourModule.service();
        DialogueBoardView view = service.dialogueBoardView(ctx.player(), circuitId, ctx.interlocutor(), ctx.anchor());
        if (!view.ready() || view.circuit() == null) {
            return List.of(disabled(RumourText.loading()));
        }
        Circuit circuit = view.circuit();
        String targetNode = rumourNode.orElse(ctx.nodeId());
        Optional<String> next = Optional.of(targetNode);
        List<ProvidedChoice> choices = new ArrayList<>();

        if (view.currentRumour() != null) {
            if (view.currentRemembered()) {
                choices.add(disabled(RumourText.choiceAlreadyRemembered()));
            } else {
                choices.add(new ProvidedChoice(
                        RumourText.choiceRemember(),
                        true,
                        Optional.empty(),
                        c -> {
                            RumourOutcome outcome = service.rememberCurrent(
                                    c.player(), circuitId, c.interlocutor(), c.anchor());
                            if (!outcome.accepted()) {
                                c.player().sendSystemMessage(outcome.message());
                            }
                        },
                        next));
            }
            if (circuit.silenceCost().isPresent()) {
                int silenceCost = circuit.silenceCost().getAsInt();
                boolean canAfford = view.carriedAur() >= silenceCost;
                choices.add(new ProvidedChoice(
                        RumourText.choiceHush(silenceCost),
                        canAfford,
                        canAfford ? Optional.empty() : Optional.of(RumourText.cannotAfford(silenceCost)),
                        c -> {
                            RumourOutcome outcome = service.hushCurrent(
                                    c.player(), circuitId, c.interlocutor(), c.anchor());
                            if (!outcome.accepted()) {
                                c.player().sendSystemMessage(outcome.message());
                            }
                        },
                        next));
            }
            if (view.unheardCount() > 0) {
                int listenCost = circuit.listenCost();
                boolean canAfford = listenCost <= 0 || view.carriedAur() >= listenCost;
                choices.add(new ProvidedChoice(
                        RumourText.choiceHearAnother(listenCost, view.unheardCount()),
                        canAfford,
                        canAfford ? Optional.empty() : Optional.of(RumourText.cannotAfford(listenCost)),
                        c -> {
                            RumourOutcome outcome = service.hearNew(
                                    c.player(), circuitId, c.interlocutor(), c.anchor());
                            if (!outcome.accepted()) {
                                c.player().sendSystemMessage(outcome.message());
                            }
                        },
                        next));
            }
            if (view.heardCount() > 1) {
                choices.add(new ProvidedChoice(
                        RumourText.choiceNextHeard(),
                        true,
                        Optional.empty(),
                        c -> service.revisitHeard(c.player(), circuitId, c.interlocutor(), c.anchor()),
                        next));
            }
        } else {
            if (view.unheardCount() > 0) {
                int listenCost = circuit.listenCost();
                boolean canAfford = listenCost <= 0 || view.carriedAur() >= listenCost;
                choices.add(new ProvidedChoice(
                        RumourText.choiceHearNew(listenCost, view.unheardCount()),
                        canAfford,
                        canAfford ? Optional.empty() : Optional.of(RumourText.cannotAfford(listenCost)),
                        c -> {
                            RumourOutcome outcome = service.hearNew(
                                    c.player(), circuitId, c.interlocutor(), c.anchor());
                            if (!outcome.accepted()) {
                                c.player().sendSystemMessage(outcome.message());
                            }
                        },
                        next));
            }
            if (view.heardCount() > 0) {
                choices.add(new ProvidedChoice(
                        RumourText.choiceRevisit(view.heardCount()),
                        true,
                        Optional.empty(),
                        c -> service.revisitHeard(c.player(), circuitId, c.interlocutor(), c.anchor()),
                        next));
            }
        }

        choices.add(new ProvidedChoice(
                RumourText.choiceLeaveOrSpread(circuit.postCost(), circuit.spreadCost()),
                true,
                Optional.empty(),
                c -> {
                    c.end();
                    service.openNextTick(c.player(), circuitId, c.interlocutor(), c.anchor(), postThen);
                },
                Optional.empty()));

        backNode.ifPresent(back -> choices.add(new ProvidedChoice(
                RumourText.choiceBack(),
                true,
                Optional.empty(),
                c -> service.clearConversation(c.player()),
                Optional.of(back))));

        return List.copyOf(choices);
    }

    private static ProvidedChoice disabled(Component text) {
        return new ProvidedChoice(text, false, Optional.empty(), DialogueAction.NONE, Optional.empty());
    }
}
