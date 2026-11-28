package town.lampas.alina.content;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import net.minecraft.advancements.predicates.ItemPredicate;
import net.minecraft.advancements.predicates.MinMaxBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.item.Instrument;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import town.lampas.haruhi.content.api.ExtensionContext;

/** Reads and validates the {@code alina:guild} extension (ALINA-PLAN §6.1). */
final class GuildReader {
    static final Set<String> GUILD_KEYS = Set.of("settings", "commissions", "volumes", "boards");
    static final Set<String> SETTINGS_KEYS =
            Set.of("board_size", "active_cap", "reset", "default_cooldown", "salt", "board_graph", "board_reach");
    static final Set<String> RESET_KEYS = Set.of("time", "zone");
    static final Set<String> BOARD_KEYS = Set.of("name", "graph", "size", "reach", "categories", "commissions");
    static final Set<String> COMMISSION_KEYS = Set.of(
            "category", "kind", "name", "hint", "proof", "cooldown", "weight", "in_rotation", "reward");
    static final Set<String> REWARD_KEYS = Set.of("loot_table", "reputation", "items", "experience");
    /** The most fixed stacks a reward holds: one main inventory, so a reward's fixed stacks fit an empty inventory. */
    static final int MAX_REWARD_ITEMS = 36;
    /**
     * The most characters the JSON of a reward's {@code items} may take. Settlement refuses an escrow over 60000
     * modified-UTF-8 bytes, where a character takes at most three, so a reward under this bound can always begin on its own.
     */
    static final int MAX_REWARD_ITEMS_JSON = 16000;
    static final Set<String> VOLUME_KEYS = Set.of("dimension", "from", "to");
    static final Set<String> ITEM_PROOF_KEYS = Set.of("type", "all_of", "any_of");
    static final Set<String> ITEM_ENTRY_KEYS = Set.of("item", "checks", "count", "consume");
    static final Set<String> CRITERION_PROOF_KEYS = Set.of("type", "trigger", "conditions", "count");
    static final Set<String> DESCENT_PROOF_KEYS = Set.of("type", "start", "finish");
    static final Set<String> PROOF_TYPES = Set.of("item", "criterion", "descent");
    static final Set<String> BEES_CHECK_KEYS = Set.of("type", "count");
    static final Set<String> STEW_EFFECT_CHECK_KEYS = Set.of("type", "effect");
    static final Set<String> INSTRUMENT_TAG_CHECK_KEYS = Set.of("type", "tag");
    static final Set<String> CATEGORIES = Set.of("A", "B", "C", "D", "E", "F");
    static final String BOARD_RESET = "board_reset";

    private GuildReader() {}

    static Optional<GuildContent> read(JsonElement value, ExtensionContext context) {
        String where = "extension " + context.id();
        Optional<Section> root = Section.of(value, where, context);
        if (root.isEmpty()) {
            return Optional.empty();
        }
        Section guild = root.get();
        guild.allowOnly(GUILD_KEYS);
        boolean boarded = guild.has("boards");

        Optional<Settings> settings = guild.has("settings")
                ? readSettings(guild.raw("settings"), where + ", settings", context, boarded)
                : missing(guild, "settings is required");
        Map<Identifier, Volume> volumes = readVolumes(guild, where, context);
        Cooldown defaultCooldown = settings.map(parsed -> parsed.values().defaultCooldown())
                .orElse(GuildSettings.DEFAULT_COOLDOWN);

        Map<Identifier, Commission> commissions = new LinkedHashMap<>();
        Map<Identifier, String> claimed = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : guild.entries("commissions").entrySet()) {
            Identifier id = Json.keyId(entry.getKey());
            if (id == null) {
                guild.add("commissions key '" + entry.getKey() + "' is not a valid id");
                continue;
            }
            if (!claim(claimed, id, entry.getKey(), "commissions", guild)) {
                continue;
            }
            readCommission(id, entry.getValue(), where + ", commission " + id, context, volumes, defaultCooldown)
                    .ifPresent(commission -> commissions.put(id, commission));
        }
        checkTriggerReferences(commissions, declared(guild.entries("volumes")), claimed.keySet(), where, context);
        // The boards are read even when the settings failed, so one validation lists every problem. They take the
        // defaults of the settings then, which are valid values, so a board does not fail for a setting that is not its own.
        GuildSettings values = settings.map(Settings::values).orElse(GuildSettings.DEFAULTS);
        Optional<Map<Identifier, Board>> boards = boarded
                ? readBoards(guild, where, context, values, commissions, claimed.keySet())
                : settings.flatMap(Settings::implicitGraph).map(graph -> Map.of(GuildContent.DEFAULT_BOARD,
                        GuildContent.implicitBoard(graph, values, commissions.keySet())));
        if (settings.isEmpty()) {
            return Optional.empty();
        }
        return boards.map(parsed -> new GuildContent(values, commissions, volumes, parsed));
    }

    /** The settings, and the graph of the implicit board, which the section names only when it has no boards. */
    private record Settings(GuildSettings values, Optional<Identifier> implicitGraph) {}

    /** The ids of a section's keys that parse, including entries whose value failed to parse. */
    private static Set<Identifier> declared(Map<String, JsonElement> entries) {
        Set<Identifier> ids = new HashSet<>();
        entries.keySet().stream().map(Json::keyId).filter(Objects::nonNull).forEach(ids::add);
        return ids;
    }

    /**
     * A criterion proof on an Alina trigger names a volume or commission of this extension. A misspelt id would make a
     * proof that can never be met.
     */
    private static void checkTriggerReferences(
            Map<Identifier, Commission> commissions,
            Set<Identifier> volumeIds,
            Set<Identifier> commissionIds,
            String where,
            ExtensionContext context) {
        for (Commission commission : commissions.values()) {
            if (!(commission.proof() instanceof Proof.Criterion criterion)) {
                continue;
            }
            String proofWhere = where + ", commission " + commission.id() + ", proof";
            TriggerReferences.volume(criterion.criterion()).filter(id -> !volumeIds.contains(id)).ifPresent(id ->
                    context.problem(proofWhere, "conditions name volume '" + id + "', which is not a volume in this "
                            + "extension"));
            TriggerReferences.commission(criterion.criterion()).filter(id -> !commissionIds.contains(id)).ifPresent(id ->
                    context.problem(proofWhere, "conditions name commission '" + id + "', which is not a commission in "
                            + "this extension"));
        }
    }

    private static <T> Optional<T> missing(Section section, String message) {
        section.add(message);
        return Optional.empty();
    }

    /** Records that {@code key} names {@code id}; false, with a problem, when an earlier key already named it. */
    static boolean claim(Map<Identifier, String> claimed, Identifier id, String key, String what, Section section) {
        String earlier = claimed.putIfAbsent(id, key);
        if (earlier == null) {
            return true;
        }
        section.add(what + " keys '" + earlier + "' and '" + key + "' both name " + id);
        return false;
    }

    /** {@code boarded} is whether the section has a {@code boards} key, which takes the graph of each board instead. */
    private static Optional<Settings> readSettings(
            JsonElement value, String where, ExtensionContext context, boolean boarded) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section settings = parsed.get();
        settings.allowOnly(SETTINGS_KEYS);
        int boardSize = settings.optional("board_size", Json.integerAtLeast(1)).orElse(GuildSettings.DEFAULT_BOARD_SIZE);
        int activeCap = settings.optional("active_cap", Json.integerAtLeast(1)).orElse(GuildSettings.DEFAULT_ACTIVE_CAP);
        LocalTime resetTime = GuildSettings.DEFAULT_RESET_TIME;
        ZoneId zone = GuildSettings.DEFAULT_ZONE;
        boolean resetOk = true;
        if (settings.has("reset")) {
            Optional<Section> reset = Section.of(settings.raw("reset"), where + ", reset", context);
            if (reset.isPresent()) {
                reset.get().allowOnly(RESET_KEYS);
                Optional<LocalTime> time = reset.get().optional("time", Json::timeOfDay);
                Optional<ZoneId> zoneId = reset.get().optional("zone", Json::zone);
                resetOk = (time.isPresent() || !reset.get().has("time")) && (zoneId.isPresent() || !reset.get().has("zone"));
                resetTime = time.orElse(resetTime);
                zone = zoneId.orElse(zone);
            } else {
                resetOk = false;
            }
        }
        Optional<Cooldown> defaultCooldown = settings.has("default_cooldown")
                ? settings.optional("default_cooldown", GuildReader::cooldown)
                : Optional.of(GuildSettings.DEFAULT_COOLDOWN);
        String salt = settings.optional("salt", Json::string).orElse("");
        Optional<Identifier> implicitGraph = Optional.empty();
        if (boarded) {
            if (settings.has("board_graph")) {
                settings.add("board_graph is not allowed with boards: each board names its own graph");
            }
        } else {
            implicitGraph = settings.required("board_graph", Json::identifier);
            implicitGraph.filter(graph -> !context.graphIds().contains(graph))
                    .ifPresent(graph -> settings.add("board_graph '" + graph + "' is not a dialogue in this bundle"));
        }
        double boardReach = GuildSettings.DEFAULT_BOARD_REACH;
        boolean reachOk = true;
        if (settings.has("board_reach")) {
            Optional<Double> reach = settings.optional("board_reach", Json::number);
            if (reach.isEmpty()) {
                reachOk = false;
            } else if (!inReach(reach.get())) {
                settings.add("board_reach must be above 0 and at most 64");
                reachOk = false;
            } else {
                boardReach = reach.get();
            }
        }

        if (!resetOk || !reachOk || defaultCooldown.isEmpty() || (!boarded && implicitGraph.isEmpty())) {
            return Optional.empty();
        }
        return Optional.of(new Settings(new GuildSettings(boardSize, activeCap, resetTime, zone, defaultCooldown.get(),
                salt, boardReach), implicitGraph));
    }

    /**
     * The boards of a section with a {@code boards} key. Each board parses on its own. A commission must be in exactly
     * one board's pool, which the board's {@code commissions} or {@code categories} put it in. The pools are checked
     * only when every board parsed, so one bad board does not also report its commissions as unassigned.
     */
    private static Optional<Map<Identifier, Board>> readBoards(
            Section guild,
            String where,
            ExtensionContext context,
            GuildSettings settings,
            Map<Identifier, Commission> commissions,
            Set<Identifier> declaredCommissions) {
        Optional<JsonObject> entries = guild.optional("boards", Json::object);
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        if (entries.get().size() == 0) {
            guild.add("boards must list at least one board");
            return Optional.empty();
        }
        Map<Identifier, String> claimed = new HashMap<>();
        Map<Identifier, Board> boards = new TreeMap<>();
        boolean complete = true;
        for (Map.Entry<String, JsonElement> entry : entries.get().entrySet()) {
            Identifier id = Json.keyId(entry.getKey());
            if (id == null) {
                guild.add("boards key '" + entry.getKey() + "' is not a valid id");
                complete = false;
                continue;
            }
            if (!claim(claimed, id, entry.getKey(), "boards", guild)) {
                complete = false;
                continue;
            }
            Optional<Board> board = readBoard(id, entry.getValue(), where + ", board " + id, context, settings,
                    declaredCommissions);
            if (board.isPresent()) {
                boards.put(id, board.get());
            } else {
                complete = false;
            }
        }
        if (boards.isEmpty()) {
            return Optional.empty();
        }
        checkGraphsDistinct(boards, guild);
        checkPools(commissions, boards, complete, guild);
        return Optional.of(boards);
    }

    /** One board: its name, graph, size, reach, categories and commissions. The defaults come from the settings. */
    private static Optional<Board> readBoard(
            Identifier id,
            JsonElement value,
            String where,
            ExtensionContext context,
            GuildSettings settings,
            Set<Identifier> declaredCommissions) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section board = parsed.get();
        board.allowOnly(BOARD_KEYS);
        Optional<Component> name = board.has("name")
                ? board.optional("name", Json.text(context.ops()))
                : Optional.of(Component.literal(id.toString()));
        Optional<Identifier> graph = board.required("graph", Json::identifier);
        graph.filter(dialogue -> !context.graphIds().contains(dialogue))
                .ifPresent(dialogue -> board.add("graph '" + dialogue + "' is not a dialogue in this bundle"));
        Optional<Integer> size = board.has("size")
                ? board.optional("size", Json.integerAtLeast(1))
                : Optional.of(settings.boardSize());
        Optional<Double> reach = board.has("reach")
                ? board.optional("reach", Json::number)
                : Optional.of(settings.boardReach());
        if (reach.isPresent() && !inReach(reach.get())) {
            board.add("reach must be above 0 and at most 64");
            reach = Optional.empty();
        }
        Optional<Set<Character>> categories = readBoardCategories(board);
        Optional<Set<Identifier>> named = readBoardCommissions(board, context, declaredCommissions);

        if (name.isEmpty() || graph.isEmpty() || size.isEmpty() || reach.isEmpty() || categories.isEmpty()
                || named.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Board(id, name.get(), graph.get(), size.get(), reach.get(), categories.get(),
                named.get()));
    }

    /** {@code categories}: a list of letters A to F. Absent is no category; a bad entry is reported by its position. */
    private static Optional<Set<Character>> readBoardCategories(Section board) {
        Set<Character> categories = new TreeSet<>();
        if (!board.has("categories")) {
            return Optional.of(categories);
        }
        Optional<JsonArray> list = board.optional("categories", Json::array);
        if (list.isEmpty()) {
            return Optional.empty();
        }
        boolean valid = true;
        for (int i = 0; i < list.get().size(); i++) {
            Optional<String> letter = Json.string(list.get().get(i)).result().filter(CATEGORIES::contains);
            if (letter.isEmpty()) {
                board.add("categories entry " + (i + 1) + " must be one of A, B, C, D, E or F");
                valid = false;
            } else {
                categories.add(letter.get().charAt(0));
            }
        }
        return valid ? Optional.of(categories) : Optional.empty();
    }

    /**
     * {@code commissions}: a list of commission ids of this section. An id that names no commission of the section is
     * reported by its position. An id that names a commission whose own entry failed still counts as one of the section.
     */
    private static Optional<Set<Identifier>> readBoardCommissions(
            Section board, ExtensionContext context, Set<Identifier> declaredCommissions) {
        Set<Identifier> named = new TreeSet<>();
        if (!board.has("commissions")) {
            return Optional.of(named);
        }
        Optional<JsonArray> list = board.optional("commissions", Json::array);
        if (list.isEmpty()) {
            return Optional.empty();
        }
        boolean valid = true;
        for (int i = 0; i < list.get().size(); i++) {
            DataResult<Identifier> id = Json.identifier(list.get().get(i));
            Optional<Identifier> found = id.result();
            if (found.isEmpty()) {
                String problem = id.error().map(error -> error.message()).orElse("is invalid");
                board.add("commissions entry " + (i + 1) + " " + problem);
                valid = false;
            } else if (!declaredCommissions.contains(found.get())) {
                board.add("commissions entry " + (i + 1) + " names commission '" + found.get()
                        + "', which is not a commission in this extension");
                valid = false;
            } else {
                named.add(found.get());
            }
        }
        return valid ? Optional.of(named) : Optional.empty();
    }

    /** No two boards may share a graph: each Notice Board of a graph would be the board of two pools. */
    private static void checkGraphsDistinct(Map<Identifier, Board> boards, Section guild) {
        Map<Identifier, Identifier> boardOfGraph = new HashMap<>();
        for (Board board : boards.values()) {
            Identifier first = boardOfGraph.putIfAbsent(board.graph(), board.id());
            if (first != null) {
                guild.add("boards " + first + " and " + board.id() + " both use graph " + board.graph());
            }
        }
    }

    /**
     * Every commission belongs to exactly one board. Those with none are reported only when every board parsed, because a
     * board that failed may be the one that holds them.
     */
    private static void checkPools(
            Map<Identifier, Commission> commissions, Map<Identifier, Board> boards, boolean complete, Section guild) {
        for (Commission commission : commissions.values()) {
            List<Identifier> holders = boards.values().stream()
                    .filter(board -> board.holds(commission))
                    .map(Board::id)
                    .toList();
            if (holders.size() > 1) {
                guild.add("commission " + commission.id() + " belongs to several boards: "
                        + holders.stream().map(Identifier::toString).collect(Collectors.joining(", ")));
            } else if (holders.isEmpty() && complete) {
                guild.add("commission " + commission.id() + " belongs to no board; list it in a board's commissions or "
                        + "give its category to a board");
            }
        }
    }

    /** Whether a reach, in blocks, is above 0 and at most 64. */
    static boolean inReach(double blocks) {
        return blocks > 0 && blocks <= 64;
    }

    /** {@code "board_reset"} or a positive ISO-8601 duration. */
    static DataResult<Cooldown> cooldown(JsonElement value) {
        if (Json.isString(value) && value.getAsString().equals(BOARD_RESET)) {
            return DataResult.success(new Cooldown.UntilBoardReset());
        }
        return Json.duration(value).map(duration -> (Cooldown) new Cooldown.Fixed(duration))
                .mapError(message -> message + ", or \"" + BOARD_RESET + "\"");
    }

    private static Map<Identifier, Volume> readVolumes(Section guild, String where, ExtensionContext context) {
        Map<Identifier, Volume> volumes = new LinkedHashMap<>();
        Map<Identifier, String> claimed = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : guild.entries("volumes").entrySet()) {
            Identifier id = Json.keyId(entry.getKey());
            if (id == null) {
                guild.add("volumes key '" + entry.getKey() + "' is not a valid id");
                continue;
            }
            if (!claim(claimed, id, entry.getKey(), "volumes", guild)) {
                continue;
            }
            Optional<Section> parsed = Section.of(entry.getValue(), where + ", volume " + id, context);
            if (parsed.isEmpty()) {
                continue;
            }
            Section volume = parsed.get();
            volume.allowOnly(VOLUME_KEYS);
            Optional<Identifier> dimension = volume.required("dimension", Json::identifier);
            Optional<BlockPos> from = volume.required("from", GuildReader::blockPos);
            Optional<BlockPos> to = volume.required("to", GuildReader::blockPos);
            Optional<ResourceKey<Level>> level = dimension.map(d -> ResourceKey.create(Registries.DIMENSION, d));
            if (level.isPresent() && !ServerLookups.dimensionExists(level.get())) {
                volume.add("dimension " + dimension.get() + " is not a dimension on this server");
                continue;
            }
            if (level.isPresent() && from.isPresent() && to.isPresent()) {
                BlockPos a = from.get();
                BlockPos b = to.get();
                volumes.put(id, new Volume(id, level.get(),
                        new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ())),
                        new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()))));
            }
        }
        return volumes;
    }

    /** {@code [x, y, z]}, whole numbers. */
    static DataResult<BlockPos> blockPos(JsonElement value) {
        if (!value.isJsonArray() || value.getAsJsonArray().size() != 3) {
            return DataResult.error(() -> "must be an array of three whole numbers [x, y, z]");
        }
        JsonArray array = value.getAsJsonArray();
        int[] coordinates = new int[3];
        for (int i = 0; i < 3; i++) {
            Optional<Integer> coordinate = Json.integer(array.get(i)).result();
            if (coordinate.isEmpty()) {
                return DataResult.error(() -> "must be an array of three whole numbers [x, y, z]");
            }
            coordinates[i] = coordinate.get();
        }
        return DataResult.success(new BlockPos(coordinates[0], coordinates[1], coordinates[2]));
    }

    private static Optional<Commission> readCommission(
            Identifier id,
            JsonElement value,
            String where,
            ExtensionContext context,
            Map<Identifier, Volume> volumes,
            Cooldown defaultCooldown) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section commission = parsed.get();
        commission.allowOnly(COMMISSION_KEYS);
        Optional<String> category = commission.required("category", Json::string);
        category.filter(letter -> !CATEGORIES.contains(letter))
                .ifPresent(letter -> commission.add("category must be one of A, B, C, D, E or F"));
        Optional<Commission.Kind> kind = commission.required("kind", GuildReader::kind);
        Optional<Component> name = commission.required("name", Json.text(context.ops()));
        Optional<Component> hint = commission.required("hint", Json.text(context.ops()));
        Optional<Proof> proof = commission.has("proof")
                ? readProof(commission.raw("proof"), where + ", proof", context, volumes)
                : missing(commission, "proof is required");
        Optional<Cooldown> cooldown = commission.optional("cooldown", GuildReader::cooldown);
        boolean feat = kind.filter(k -> k == Commission.Kind.FEAT).isPresent();
        if (feat && commission.has("cooldown")) {
            commission.add("cooldown is not allowed on a feat, which is completed once");
        }
        int weight = commission.optional("weight", Json.integerAtLeast(1)).orElse(1);
        boolean inRotation = commission.optional("in_rotation", Json::bool).orElse(true);
        Optional<Reward> reward = commission.has("reward")
                ? readReward(commission.raw("reward"), where + ", reward", context)
                : Optional.of(Reward.NONE);

        boolean valid = category.filter(CATEGORIES::contains).isPresent() && kind.isPresent() && name.isPresent()
                && hint.isPresent() && proof.isPresent() && reward.isPresent()
                && (cooldown.isPresent() || !commission.has("cooldown")) && !(feat && commission.has("cooldown"));
        if (!valid) {
            return Optional.empty();
        }
        Optional<Cooldown> effective = feat ? Optional.empty() : Optional.of(cooldown.orElse(defaultCooldown));
        return Optional.of(new Commission(id, category.get().charAt(0), kind.get(), name.get(), hint.get(), proof.get(),
                effective, weight, inRotation, reward.get()));
    }

    private static DataResult<Commission.Kind> kind(JsonElement value) {
        return Json.string(value).flatMap(text -> switch (text) {
            case "repeatable" -> DataResult.success(Commission.Kind.REPEATABLE);
            case "feat" -> DataResult.success(Commission.Kind.FEAT);
            default -> DataResult.error(() -> "must be repeatable or feat");
        });
    }

    /**
     * A reward object: {@code loot_table} (must exist on the running server), {@code items} (fixed stacks, delivered after the
     * rolled loot table), {@code experience} (points, 0 or more) and {@code reputation}. Every problem is reported in one pass.
     * The reward is empty when any key that is present failed.
     */
    static Optional<Reward> readReward(JsonElement value, String where, ExtensionContext context) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section reward = parsed.get();
        reward.allowOnly(REWARD_KEYS);
        Optional<Identifier> lootTable = reward.optional("loot_table", Json::identifier);
        Optional<Integer> reputation = reward.optional("reputation", Json.integerAtLeast(0));
        Optional<Integer> experience = reward.optional("experience", Json.integerAtLeast(0));
        Optional<List<ItemStack>> items = reward.has("items")
                ? readRewardItems(reward, where, context)
                : Optional.of(List.of());
        boolean lootTableMissing = lootTable.isPresent() && !ServerLookups.lootTableExists(lootTable.get());
        if (lootTableMissing) {
            reward.add("loot_table " + lootTable.get() + " does not exist on this server");
        }
        if ((reward.has("loot_table") && lootTable.isEmpty()) || (reward.has("reputation") && reputation.isEmpty())
                || (reward.has("experience") && experience.isEmpty()) || (reward.has("items") && items.isEmpty())
                || lootTableMissing) {
            return Optional.empty();
        }
        return Optional.of(new Reward(lootTable, reputation.orElse(0), items.get(), experience.orElse(0)));
    }

    /**
     * {@code items}: a non-empty array of at most {@link #MAX_REWARD_ITEMS} stacks. Every entry is read, so each entry's problem
     * is reported. Empty when any problem was found.
     */
    private static Optional<List<ItemStack>> readRewardItems(Section reward, String where, ExtensionContext context) {
        Optional<JsonArray> entries = reward.optional("items", Json::array);
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        if (entries.get().isEmpty()) {
            reward.add("items must not be empty");
            return Optional.empty();
        }
        boolean valid = true;
        if (entries.get().size() > MAX_REWARD_ITEMS) {
            reward.add("items must have at most " + MAX_REWARD_ITEMS + " entries, which fit one main inventory");
            valid = false;
        }
        int length = entries.get().toString().length();
        if (length > MAX_REWARD_ITEMS_JSON) {
            reward.add("items is " + length + " characters of JSON, above the " + MAX_REWARD_ITEMS_JSON
                    + " a reward may hold, so settlement could not save it");
            valid = false;
        }
        List<ItemStack> stacks = new ArrayList<>();
        for (int i = 0; i < entries.get().size(); i++) {
            Optional<ItemStack> stack = readRewardStack(entries.get().get(i), where + ", items entry " + (i + 1), context);
            stack.ifPresent(stacks::add);
            valid &= stack.isPresent();
        }
        return valid ? Optional.of(List.copyOf(stacks)) : Optional.empty();
    }

    /**
     * One entry of {@code items}: an item stack parsed as a shop offer's item is, with the codec's problems, but without the
     * currency and container checks, since a reward may give either. One entry is one stack, so a count above the item's
     * stack size is refused, which keeps {@link #MAX_REWARD_ITEMS} a bound on the slots the fixed stacks take. The stack
     * must also pass vanilla's {@link ItemStack#validateStrict}, which the codec does not run: a reward may be a filled
     * container, and its contents must be stacks vanilla allows.
     */
    private static Optional<ItemStack> readRewardStack(JsonElement value, String where, ExtensionContext context) {
        DataResult<ItemStack> result;
        try {
            result = Json.strict(ItemStack.CODEC, context.ops()).apply(value);
        } catch (RuntimeException e) {
            context.problem(where, "could not be parsed: " + e.getMessage());
            return Optional.empty();
        }
        Optional<ItemStack> stack = result.result();
        if (stack.isEmpty()) {
            context.problem(where, result.error().map(error -> error.message()).orElse("is invalid"));
            return Optional.empty();
        }
        int count = stack.get().getCount();
        int stackSize = stack.get().getMaxStackSize();
        if (count > stackSize) {
            context.problem(where, "count " + count + " is above its stack size, " + stackSize);
            return Optional.empty();
        }
        Optional<String> invalid = ItemStack.validateStrict(stack.get()).error().map(error -> error.message());
        if (invalid.isPresent()) {
            context.problem(where, invalid.get());
            return Optional.empty();
        }
        return stack;
    }

    private static Optional<Proof> readProof(
            JsonElement value, String where, ExtensionContext context, Map<Identifier, Volume> volumes) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section proof = parsed.get();
        Optional<String> type = proof.required("type", Json::string);
        return switch (type.orElse("")) {
            case "item" -> readItemProof(proof, where, context);
            case "criterion" -> {
                proof.allowOnly(CRITERION_PROOF_KEYS);
                yield CriterionReader.read(proof, "count").map(Proof.Criterion::new);
            }
            case "descent" -> readDescentProof(proof, volumes);
            default -> {
                // Without a known type, still report keys no proof type has.
                proof.allowOnly(union(ITEM_PROOF_KEYS, CRITERION_PROOF_KEYS, DESCENT_PROOF_KEYS));
                if (type.isPresent()) {
                    proof.add("type must be item, criterion or descent");
                }
                yield Optional.empty();
            }
        };
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        Set<String> all = new HashSet<>();
        for (Set<String> set : sets) {
            all.addAll(set);
        }
        return all;
    }

    private static Optional<Proof> readDescentProof(Section proof, Map<Identifier, Volume> volumes) {
        proof.allowOnly(DESCENT_PROOF_KEYS);
        Optional<Identifier> start = proof.required("start", Json::identifier);
        Optional<Identifier> finish = proof.required("finish", Json::identifier);
        start.filter(id -> !volumes.containsKey(id))
                .ifPresent(id -> proof.add("start '" + id + "' is not a volume in this extension"));
        finish.filter(id -> !volumes.containsKey(id))
                .ifPresent(id -> proof.add("finish '" + id + "' is not a volume in this extension"));
        if (start.isEmpty() || finish.isEmpty() || !volumes.containsKey(start.get()) || !volumes.containsKey(finish.get())) {
            return Optional.empty();
        }
        if (start.get().equals(finish.get())) {
            proof.add("start and finish must be different volumes");
            return Optional.empty();
        }
        return Optional.of(new Proof.Descent(start.get(), finish.get()));
    }

    private static Optional<Proof> readItemProof(Section proof, String where, ExtensionContext context) {
        proof.allowOnly(ITEM_PROOF_KEYS);
        boolean allOf = proof.has("all_of");
        boolean exactlyOne = allOf != proof.has("any_of");
        if (!exactlyOne) {
            proof.add("needs exactly one of all_of and any_of");
        }
        boolean valid = exactlyOne;
        List<Proof.Entry> entries = new ArrayList<>();
        // Read every list that is present, so its entries' problems are reported too.
        for (String key : List.of("all_of", "any_of")) {
            if (!proof.has(key)) {
                continue;
            }
            List<JsonElement> elements = proof.elements(key);
            if (elements.isEmpty()) {
                if (proof.raw(key).isJsonArray()) {
                    proof.add(key + " must list at least one item");
                }
                valid = false;
            }
            for (int i = 0; i < elements.size(); i++) {
                Optional<Proof.Entry> entry =
                        readItemEntry(elements.get(i), where + ", " + key + " entry " + (i + 1), context);
                entry.ifPresent(entries::add);
                valid &= entry.isPresent();
            }
        }
        return valid ? Optional.of(new Proof.Items(allOf, entries)) : Optional.empty();
    }

    private static Optional<Proof.Entry> readItemEntry(JsonElement value, String where, ExtensionContext context) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section entry = parsed.get();
        entry.allowOnly(ITEM_ENTRY_KEYS);
        boolean countInItem = entry.has("item") && entry.raw("item").isJsonObject()
                && entry.raw("item").getAsJsonObject().has("count");
        Optional<ItemPredicate> item;
        if (countInItem) {
            entry.add("item must not have a count; give the entry's count instead");
            item = Optional.empty();
        } else {
            item = entry.required("item", Json.strict(ItemPredicate.CODEC, context.ops()));
        }
        Optional<Integer> count = entry.has("count")
                ? entry.optional("count", Json.integerAtLeast(1))
                : Optional.of(1);
        Optional<Boolean> consume = entry.has("consume") ? entry.optional("consume", Json::bool) : Optional.of(true);
        List<JsonElement> checkElements = entry.elements("checks");
        List<ItemCheck> checks = new ArrayList<>();
        boolean valid = item.isPresent() && count.isPresent() && consume.isPresent()
                && (!entry.has("checks") || entry.raw("checks").isJsonArray());
        for (int i = 0; i < checkElements.size(); i++) {
            Optional<ItemCheck> check = readCheck(checkElements.get(i), where + ", check " + (i + 1), context);
            check.ifPresent(checks::add);
            valid &= check.isPresent();
        }
        return valid ? Optional.of(new Proof.Entry(item.get(), checks, count.get(), consume.get())) : Optional.empty();
    }

    private static Optional<ItemCheck> readCheck(JsonElement value, String where, ExtensionContext context) {
        Optional<Section> parsed = Section.of(value, where, context);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        Section check = parsed.get();
        Optional<Identifier> type = check.required("type", Json::identifier);
        if (type.isEmpty()) {
            check.allowOnly(union(BEES_CHECK_KEYS, STEW_EFFECT_CHECK_KEYS, INSTRUMENT_TAG_CHECK_KEYS));
            return Optional.empty();
        }
        if (type.get().equals(ItemCheck.BEES)) {
            check.allowOnly(BEES_CHECK_KEYS);
            return check.required("count", Json.strict(MinMaxBounds.Ints.CODEC, context.ops()))
                    .map(ItemCheck.BeeCount::new);
        }
        if (type.get().equals(ItemCheck.STEW_EFFECT)) {
            check.allowOnly(STEW_EFFECT_CHECK_KEYS);
            Optional<Identifier> effect = check.required("effect", Json::identifier);
            if (effect.isEmpty()) {
                return Optional.empty();
            }
            Optional<Holder.Reference<MobEffect>> holder = BuiltInRegistries.MOB_EFFECT.get(effect.get());
            if (holder.isEmpty()) {
                check.add("effect " + effect.get() + " is not a registered effect");
                return Optional.empty();
            }
            return Optional.of(new ItemCheck.StewEffect(holder.get()));
        }
        if (type.get().equals(ItemCheck.INSTRUMENT_TAG)) {
            check.allowOnly(INSTRUMENT_TAG_CHECK_KEYS);
            Optional<Identifier> tag = check.required("tag", Json::identifier);
            if (tag.isEmpty()) {
                return Optional.empty();
            }
            TagKey<Instrument> key = TagKey.create(Registries.INSTRUMENT, tag.get());
            if (!ServerLookups.tagExists(key)) {
                check.add("tag #" + tag.get() + " is not an instrument tag on this server");
                return Optional.empty();
            }
            return Optional.of(new ItemCheck.InstrumentTag(key));
        }
        check.allowOnly(union(BEES_CHECK_KEYS, STEW_EFFECT_CHECK_KEYS, INSTRUMENT_TAG_CHECK_KEYS));
        check.add("type " + type.get() + " is not an item check; use alina:bees, alina:stew_effect or alina:instrument_tag");
        return Optional.empty();
    }
}
