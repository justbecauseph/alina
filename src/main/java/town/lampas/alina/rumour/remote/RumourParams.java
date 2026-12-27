package town.lampas.alina.rumour.remote;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Lenient JSON-RPC parameter reader for {@code alina:rumour/*} management methods, returning clean {@code invalid}
 * answers instead of failing vanilla JSON-RPC decoding. Supports snake_case keys with optional camelCase aliases for
 * interoperability.
 */
final class RumourParams {
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");

    static final class Invalid extends Exception {
        private final String field;

        Invalid(String field, String message) {
            super(message, null, false, false);
            this.field = field;
        }

        String field() {
            return field;
        }
    }

    private final JsonObject object;

    private RumourParams(JsonObject object) {
        this.object = object;
    }

    static RumourParams of(@Nullable JsonElement param) throws Invalid {
        if (param == null || param.isJsonNull()) {
            return new RumourParams(new JsonObject());
        }
        if (!param.isJsonObject()) {
            throw new Invalid("", "the param must be a JSON object");
        }
        return new RumourParams(param.getAsJsonObject());
    }

    private @Nullable JsonElement field(String primary, @Nullable String alias) {
        JsonElement value = object.get(primary);
        if ((value == null || value.isJsonNull()) && alias != null) {
            value = object.get(alias);
        }
        return value;
    }

    Optional<String> optionalString(String primary, @Nullable String alias) throws Invalid {
        JsonElement element = field(primary, alias);
        if (element == null || element.isJsonNull()) {
            return Optional.empty();
        }
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isString()) {
            throw new Invalid(primary, primary + " must be a string");
        }
        return Optional.of(primitive.getAsString());
    }

    Optional<Boolean> optionalBool(String primary, @Nullable String alias) throws Invalid {
        JsonElement element = field(primary, alias);
        if (element == null || element.isJsonNull()) {
            return Optional.empty();
        }
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isBoolean()) {
            throw new Invalid(primary, primary + " must be a boolean");
        }
        return Optional.of(primitive.getAsBoolean());
    }

    OptionalLong optionalWhole(String primary, @Nullable String alias, long min) throws Invalid {
        JsonElement element = field(primary, alias);
        if (element == null || element.isJsonNull()) {
            return OptionalLong.empty();
        }
        if (!(element instanceof JsonPrimitive primitive) || !primitive.isNumber()
                || !DIGITS.matcher(primitive.getAsString()).matches()) {
            throw new Invalid(primary, primary + " must be a whole number of at least " + min);
        }
        long value;
        try {
            value = Long.parseLong(primitive.getAsString());
        } catch (NumberFormatException e) {
            value = Long.MAX_VALUE;
        }
        if (value < min) {
            throw new Invalid(primary, primary + " must be a whole number of at least " + min);
        }
        return OptionalLong.of(value);
    }

    Optional<Identifier> optionalIdentifier(String primary, @Nullable String alias) throws Invalid {
        Optional<String> text = optionalString(primary, alias);
        if (text.isEmpty() || text.get().isBlank()) {
            return Optional.empty();
        }
        Identifier id = Identifier.tryParse(text.get());
        if (id == null) {
            throw new Invalid(primary, primary + " must be a valid identifier");
        }
        return Optional.of(id);
    }

    UUID requiredUuid(String primary, @Nullable String alias) throws Invalid {
        Optional<String> text = optionalString(primary, alias);
        if (text.isEmpty() || text.get().isBlank()) {
            throw new Invalid(primary, primary + " is required");
        }
        if (!UUID_TEXT.matcher(text.get()).matches()) {
            throw new Invalid(primary, primary + " must be a dashed UUID");
        }
        return UUID.fromString(text.get());
    }
}
