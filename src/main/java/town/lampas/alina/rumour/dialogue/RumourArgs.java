package town.lampas.alina.rumour.dialogue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import java.util.Optional;
import java.util.Set;
import net.minecraft.resources.Identifier;
import town.lampas.alina.content.AlinaContent;
import town.lampas.alina.content.RumoursContent;
import town.lampas.haruhi.content.model.DialogueGraph;
import town.lampas.haruhi.dialogue.api.ParseContext;

/** Argument parser for Alina's rumour dialogue providers, conditions, and actions. */
final class RumourArgs {

    static final class Invalid extends RuntimeException {
        private Invalid(String message) {
            super(message, null, false, false);
        }
    }

    @FunctionalInterface
    interface Body<T> {
        T read(RumourArgs args);
    }

    private final JsonObject json;
    private final ParseContext context;

    private RumourArgs(JsonObject json, ParseContext context) {
        this.json = json;
        this.context = context;
    }

    static <T> DataResult<T> parse(
            ParseContext context, String type, JsonObject json, Set<String> allowed, Body<T> body) {
        try {
            RumourArgs args = new RumourArgs(json, context);
            for (String key : json.keySet()) {
                if (!allowed.contains(key)) {
                    throw new Invalid("no argument named '" + key + "'");
                }
            }
            return DataResult.success(body.read(args));
        } catch (Invalid e) {
            String message = context.where() + type + ": " + e.getMessage();
            return DataResult.error(() -> message);
        }
    }

    private boolean has(String key) {
        return json.has(key) && !json.get(key).isJsonNull();
    }

    private JsonElement require(String key) {
        if (!has(key)) {
            throw new Invalid("'" + key + "' is required");
        }
        return json.get(key);
    }

    String string(String key) {
        JsonElement element = require(key);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString() || element.getAsString().isEmpty()) {
            throw new Invalid("'" + key + "' must be a non-empty string");
        }
        return element.getAsString();
    }

    /** Required circuit id that must exist in the bundle's {@code alina:rumours} section. */
    Identifier circuit(String key) {
        String text = string(key);
        Identifier id = Identifier.tryParse(text);
        if (id == null) {
            throw new Invalid("'" + key + "' is not an id: " + text);
        }
        RumoursContent rumours = context.extension(AlinaContent.RUMOURS).orElseThrow(() -> new Invalid(
                "the bundle has no alina:rumours section, so '" + key + "' cannot name a circuit"));
        if (!rumours.circuits().containsKey(id)) {
            throw new Invalid("'" + key + "' names '" + id + "', which is not a circuit of alina:rumours in this bundle");
        }
        return id;
    }

    /** Optional node id in the same graph. */
    Optional<String> node(String key) {
        if (!has(key)) {
            return Optional.empty();
        }
        String name = string(key);
        DialogueGraph graph = context.bundle().dialogues().get(context.graphId());
        if (graph != null && !graph.nodes().containsKey(name)) {
            throw new Invalid("'" + key + "' names '" + name + "', which is not a node of this graph");
        }
        return Optional.of(name);
    }

    /** Optional graph id in the bundle. */
    Optional<Identifier> graph(String key) {
        if (!has(key)) {
            return Optional.empty();
        }
        String text = string(key);
        Identifier id = Identifier.tryParse(text);
        if (id == null) {
            throw new Invalid("'" + key + "' is not an id: " + text);
        }
        if (!context.bundle().dialogues().containsKey(id)) {
            throw new Invalid("'" + key + "' names '" + id + "', which is not a graph of this bundle");
        }
        return Optional.of(id);
    }
}
