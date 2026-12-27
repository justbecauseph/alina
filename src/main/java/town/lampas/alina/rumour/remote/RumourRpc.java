package town.lampas.alina.rumour.remote;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.jsonrpc.IncomingRpcMethod;
import net.minecraft.server.jsonrpc.api.Schema;
import net.minecraft.util.ExtraCodecs;
import org.jspecify.annotations.Nullable;
import town.lampas.alina.Alina;

/**
 * Registers the five {@code alina:rumour/*} Management Protocol (JSON-RPC) methods off the server thread
 * ({@code notOnMainThread()}): {@code list}, {@code remove}, {@code mute}, {@code unmute}, and {@code mutes}.
 */
public final class RumourRpc {
    public static final Identifier LIST = Alina.id("rumour/list");
    public static final Identifier REMOVE = Alina.id("rumour/remove");
    public static final Identifier MUTE = Alina.id("rumour/mute");
    public static final Identifier UNMUTE = Alina.id("rumour/unmute");
    public static final Identifier MUTES = Alina.id("rumour/mutes");
    public static final List<Identifier> ALL = List.of(LIST, REMOVE, MUTE, UNMUTE, MUTES);

    private static final Codec<JsonElement> ANY = ExtraCodecs.JSON;
    private static final Schema<Long> LONG_SCHEMA = Schema.ofType("integer", Codec.LONG);

    private static final Schema<JsonElement> ANSWER = object()
            .withField("status", Schema.STRING_SCHEMA)
            .withField("message", Schema.STRING_SCHEMA);

    private static final Schema<JsonElement> CIRCUIT_SCHEMA = object()
            .withField("id", Schema.STRING_SCHEMA)
            .withField("label", Schema.STRING_SCHEMA)
            .withField("scope", Schema.STRING_SCHEMA);

    private static final Schema<JsonElement> RUMOUR_SCHEMA = object()
            .withField("id", Schema.UUID_SCHEMA)
            .withField("circuit_id", Schema.STRING_SCHEMA)
            .withField("circuit_label", Schema.STRING_SCHEMA)
            .withField("anchor_key", Schema.STRING_SCHEMA)
            .withField("origin_label", Schema.STRING_SCHEMA)
            .withField("body", Schema.STRING_SCHEMA)
            .withField("anonymous", Schema.BOOL_SCHEMA)
            .withField("anonymous_label", Schema.STRING_SCHEMA)
            .withField("author_uuid", Schema.UUID_SCHEMA)
            .withField("author_name_snapshot", Schema.STRING_SCHEMA)
            .withField("origin_rumour_id", Schema.UUID_SCHEMA)
            .withField("hop_count", Schema.INT_SCHEMA)
            .withField("status", Schema.STRING_SCHEMA)
            .withField("silenced_by_uuid", Schema.UUID_SCHEMA)
            .withField("silenced_at", Schema.STRING_SCHEMA)
            .withField("moderated_by", Schema.STRING_SCHEMA)
            .withField("moderation_reason", Schema.STRING_SCHEMA)
            .withField("moderated_at", Schema.STRING_SCHEMA)
            .withField("created_at", Schema.STRING_SCHEMA)
            .withField("expires_at", Schema.STRING_SCHEMA);

    private static final Schema<JsonElement> MUTE_SCHEMA = object()
            .withField("player_uuid", Schema.UUID_SCHEMA)
            .withField("muted_by", Schema.STRING_SCHEMA)
            .withField("reason", Schema.STRING_SCHEMA)
            .withField("muted_at", Schema.STRING_SCHEMA)
            .withField("expires_at", Schema.STRING_SCHEMA);

    private RumourRpc() {}

    public static void register(Supplier<@Nullable RumourMethods> methods) {
        register(LIST, "Alina: list active or historical rumours with optional author identity for admins",
                methods, RumourMethods::list,
                object().withField("circuit", Schema.STRING_SCHEMA)
                        .withField("status", Schema.STRING_SCHEMA)
                        .withField("limit", Schema.INT_SCHEMA)
                        .withField("include_authors", Schema.BOOL_SCHEMA),
                ANSWER.withField("circuits", CIRCUIT_SCHEMA.asArray())
                        .withField("rumours", RUMOUR_SCHEMA.asArray()));
        register(REMOVE, "Alina: moderate a rumour and optionally cascade to spread copies",
                methods, RumourMethods::remove,
                object().withField("rumour_id", Schema.UUID_SCHEMA)
                        .withField("cascade", Schema.BOOL_SCHEMA)
                        .withField("reason", Schema.STRING_SCHEMA)
                        .withField("actor", Schema.STRING_SCHEMA),
                ANSWER.withField("rumour_id", Schema.UUID_SCHEMA)
                        .withField("cascade", Schema.BOOL_SCHEMA)
                        .withField("removed_count", Schema.INT_SCHEMA)
                        .withField("removed_ids", Schema.UUID_SCHEMA.asArray()));
        register(MUTE, "Alina: mute a player from posting or spreading rumours",
                methods, RumourMethods::mute,
                object().withField("player_uuid", Schema.UUID_SCHEMA)
                        .withField("duration_seconds", LONG_SCHEMA)
                        .withField("reason", Schema.STRING_SCHEMA)
                        .withField("actor", Schema.STRING_SCHEMA),
                ANSWER.withField("mute", MUTE_SCHEMA));
        register(UNMUTE, "Alina: remove a player's rumour mute",
                methods, RumourMethods::unmute,
                object().withField("player_uuid", Schema.UUID_SCHEMA)
                        .withField("actor", Schema.STRING_SCHEMA),
                ANSWER.withField("player_uuid", Schema.UUID_SCHEMA)
                        .withField("removed", Schema.BOOL_SCHEMA));
        register(MUTES, "Alina: list active rumour mutes",
                methods, RumourMethods::mutes,
                object(),
                ANSWER.withField("mutes", MUTE_SCHEMA.asArray()));
    }

    private static void register(
            Identifier id,
            String description,
            Supplier<@Nullable RumourMethods> methods,
            BiFunction<RumourMethods, @Nullable JsonElement, JsonObject> handler,
            Schema<JsonElement> params,
            Schema<JsonElement> answer) {
        IncomingRpcMethod<JsonElement, JsonElement> built = IncomingRpcMethod
                .<JsonElement, JsonElement>method((api, param, client) -> answer(methods.get(), handler, param))
                .description(description)
                .param("params", params)
                .response("result", answer)
                .notOnMainThread()
                .build();
        Registry.register(BuiltInRegistries.INCOMING_RPC_METHOD, id, built);
    }

    private static JsonElement answer(
            @Nullable RumourMethods methods,
            BiFunction<RumourMethods, @Nullable JsonElement, JsonObject> handler,
            @Nullable JsonElement param) {
        if (methods == null) {
            JsonObject answer = new JsonObject();
            answer.addProperty("status", "unavailable");
            answer.addProperty("message", "The server has not started");
            return answer;
        }
        return handler.apply(methods, param);
    }

    private static Schema<JsonElement> object() {
        return Schema.record(ANY);
    }
}
