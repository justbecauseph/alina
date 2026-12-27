package town.lampas.alina.content;

import town.lampas.alina.Alina;
import town.lampas.haruhi.api.HaruhiServices;
import town.lampas.haruhi.content.api.ContentExtensionKey;
import town.lampas.haruhi.content.api.ContentExtensions;

/**
 * Owned by the content component. Registers Alina's four sections of the haruhi bundle, {@code alina:guild},
 * {@code alina:achievements}, {@code alina:trade} and {@code alina:rumours}, and reads them from the active bundle.
 */
public final class AlinaContent {
    public static final ContentExtensionKey<GuildContent> GUILD =
            new ContentExtensionKey<>(Alina.id("guild"), GuildContent.class);
    public static final ContentExtensionKey<AchievementsContent> ACHIEVEMENTS =
            new ContentExtensionKey<>(Alina.id("achievements"), AchievementsContent.class);
    public static final ContentExtensionKey<TradeContent> TRADE =
            new ContentExtensionKey<>(Alina.id("trade"), TradeContent.class);
    public static final ContentExtensionKey<RumoursContent> RUMOURS =
            new ContentExtensionKey<>(Alina.id("rumours"), RumoursContent.class);

    private AlinaContent() {}

    /** Registers all four extensions with haruhi. Call from {@code onInitialize}, after the criterion trigger types. */
    public static void init() {
        ServerLookups.init();
        ContentExtensions.register(GUILD.id(), GuildContent.class,
                (section, context) -> GuildReader.read(section, new CountingContext(context)));
        ContentExtensions.register(ACHIEVEMENTS.id(), AchievementsContent.class, AchievementsReader::read);
        ContentExtensions.register(TRADE.id(), TradeContent.class, TradeReader::read);
        ContentExtensions.register(RUMOURS.id(), RumoursContent.class, RumoursReader::read);
    }

    /** The active bundle's {@code alina:guild} section, or {@link GuildContent#EMPTY}. Server thread only. */
    public static GuildContent guild() {
        return HaruhiServices.content().active().extension(GUILD).orElse(GuildContent.EMPTY);
    }

    /** The active bundle's {@code alina:achievements} section, or {@link AchievementsContent#EMPTY}. */
    public static AchievementsContent achievements() {
        return HaruhiServices.content().active().extension(ACHIEVEMENTS).orElse(AchievementsContent.EMPTY);
    }

    /** The active bundle's {@code alina:trade} section, or {@link TradeContent#EMPTY}. Server thread only. */
    public static TradeContent trade() {
        return HaruhiServices.content().active().extension(TRADE).orElse(TradeContent.EMPTY);
    }

    /** The active bundle's {@code alina:rumours} section, or {@link RumoursContent#EMPTY}. Server thread only. */
    public static RumoursContent rumours() {
        return HaruhiServices.content().active().extension(RUMOURS).orElse(RumoursContent.EMPTY);
    }
}
