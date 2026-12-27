package town.lampas.alina.rumour.network;

import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * One remembered, unexpired rumour shown in the "Spread a rumour" tab of {@code LeaveRumourScreen}.
 *
 * @param rumourId the source rumour's UUID
 * @param body plain sanitized rumour text
 * @param originLabel human-readable origin label (e.g. "The Magic Carpet" or "Local Guild Post (120, -450)")
 * @param hopCount how many times this rumour has already travelled (0 = original)
 * @param remainingSeconds seconds until the source rumour expires (at least 0)
 */
public record RememberedRumourView(
        UUID rumourId,
        String body,
        String originLabel,
        int hopCount,
        long remainingSeconds) {

    public static final int MAX_BODY_WIRE_LENGTH = 512;
    public static final int MAX_LABEL_WIRE_LENGTH = 128;

    public static final StreamCodec<RegistryFriendlyByteBuf, RememberedRumourView> STREAM_CODEC =
            StreamCodec.composite(
                    UUIDUtil.STREAM_CODEC, RememberedRumourView::rumourId,
                    ByteBufCodecs.stringUtf8(MAX_BODY_WIRE_LENGTH), RememberedRumourView::body,
                    ByteBufCodecs.stringUtf8(MAX_LABEL_WIRE_LENGTH), RememberedRumourView::originLabel,
                    ByteBufCodecs.VAR_INT, RememberedRumourView::hopCount,
                    ByteBufCodecs.VAR_LONG, RememberedRumourView::remainingSeconds,
                    RememberedRumourView::new);

    public RememberedRumourView {
        Objects.requireNonNull(rumourId, "rumourId");
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(originLabel, "originLabel");
        if (hopCount < 0) {
            throw new IllegalArgumentException("hopCount must not be negative, was " + hopCount);
        }
        if (remainingSeconds < 0) {
            throw new IllegalArgumentException("remainingSeconds must not be negative, was " + remainingSeconds);
        }
    }
}
