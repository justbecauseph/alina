package town.lampas.alina.client.rumour;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;
import town.lampas.alina.client.rumour.RumourLayout.Box;
import town.lampas.alina.client.rumour.RumourLayout.SpreadParts;
import town.lampas.alina.client.rumour.RumourLayout.WhisperParts;
import town.lampas.alina.rumour.network.RememberedRumourView;
import town.lampas.alina.rumour.network.RumourClosePayload;
import town.lampas.alina.rumour.network.RumourOpenPayload;
import town.lampas.alina.rumour.network.RumourPostPayload;
import town.lampas.alina.rumour.network.RumourResultPayload;
import town.lampas.alina.rumour.network.RumourSpreadPayload;
import town.lampas.haruhi.client.api.DialogueStyleScreen;

/**
 * Compact Maraha-styled screen for whispering a new rumour or spreading one of the player's remembered rumours.
 *
 * <p>Uses the Maraha dark palette ({@code vault}, {@code dusk-raised}, {@code gilt}, {@code miasma}, {@code bone},
 * {@code sandstone}, {@code ash}) with square corners, 1px hairline borders, zero drop shadows, and at most one filled
 * gilt primary action per view. Closing always sends one {@link RumourClosePayload} so any configured Haruhi
 * {@code then} graph resumes cleanly.
 */
public final class LeaveRumourScreen extends Screen implements DialogueStyleScreen {
    // Maraha Design System v2 ARGB tokens (dark-only, zero red, square corners)
    private static final int VAULT = 0xEE110E1C;
    private static final int VAULT_DEEP = 0xFF08070E;
    private static final int DUSK_RAISED = 0xF2211A30;
    private static final int DUSK_HOVER = 0xFF2B223E;
    private static final int HAIRLINE = 0x26ECE6DA;
    private static final int HAIRLINE_STRONG = 0x5CC8BCAE;
    private static final int HAIRLINE_GILT = 0x99E2B45C;
    private static final int GILT = 0xFFE2B45C;
    private static final int GILT_BRIGHT = 0xFFF0CB7E;
    private static final int MIASMA = 0xFF9DAF95;
    private static final int MIASMA_DEEP = 0xFF5E6F5A;
    private static final int BONE = 0xFFECE6DA;
    private static final int SANDSTONE = 0xFFC8BCAE;
    private static final int ASH = 0xFFA49DB0;
    private static final int DISABLED_FILL = 0xCC181426;

    private static final int LINE_GAP = 2;

    private enum Tab {
        WHISPER,
        SPREAD
    }

    @FunctionalInterface
    private interface ClickAction {
        void run();
    }

    private record Control(Box box, boolean enabled, ClickAction action) {}

    private final RumourOpenPayload open;
    private final List<Control> controls = new ArrayList<>();
    private Tab tab = Tab.WHISPER;
    private String draftBody = "";
    private boolean anonymous = false;
    private UUID selectedRememberedId;
    private int listScroll;
    private boolean awaitingResult;
    private boolean closedSent;
    private Component serverFeedback;
    private EditBox inputBox;
    private RumourLayout layout;

    public LeaveRumourScreen(RumourOpenPayload open) {
        super(Component.literal(open.circuitLabel()));
        this.open = open;
        if (!open.rememberedRumours().isEmpty()) {
            this.selectedRememberedId = open.rememberedRumours().getFirst().rumourId();
        }
    }

    public int sessionId() {
        return open.sessionId();
    }

    @Override
    public OptionalInt hudBoxTop() {
        return layout == null ? OptionalInt.empty() : OptionalInt.of(layout.panel().y0());
    }

    void showResult(RumourResultPayload payload) {
        awaitingResult = false;
        if (payload.closeScreen()) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null) {
                minecraft.player.sendSystemMessage(payload.message());
            }
            onClose();
            return;
        }
        serverFeedback = payload.message();
        relayout();
        syncInputWidget();
    }

    @Override
    protected void init() {
        clearWidgets();
        relayout();
        WhisperParts parts = layout.whisperParts();
        Box box = parts.inputBox();
        int editX = box.x0() + 5;
        int editY = box.y0() + Math.max(1, (box.height() - font.lineHeight) / 2);
        int editWidth = Math.max(1, box.width() - 10);
        int editHeight = font.lineHeight + 2;

        inputBox = new EditBox(
                font,
                editX,
                editY,
                editWidth,
                editHeight,
                Component.translatableWithFallback("alina.rumour.screen.whisper_label", "Your whisper"));
        inputBox.setBordered(false);
        inputBox.setTextColor(BONE);
        inputBox.setTextColorUneditable(ASH);
        inputBox.setMaxLength(Math.min(RumourPostPayload.MAX_WIRE_BODY_LENGTH, Math.max(open.maxLength() + 64, 240)));
        inputBox.setHint(Component.translatableWithFallback(
                "alina.rumour.screen.whisper_hint", "Type a short, single-line rumour..."));
        inputBox.setValue(draftBody);
        inputBox.setResponder(value -> {
            draftBody = value;
            if (serverFeedback != null) {
                serverFeedback = null;
                relayout();
            }
        });
        addWidget(inputBox);
        syncInputWidget();
    }

    private void relayout() {
        if (width <= 0 || height <= 0) {
            return;
        }
        Component banner = activeBanner();
        int bannerLines = 0;
        if (banner != null) {
            int probeWidth = Math.max(
                    1,
                    Math.min(width - 2 * RumourLayout.MARGIN, RumourLayout.MAX_PANEL_WIDTH)
                            - 2 * RumourLayout.PADDING_X
                            - 12);
            bannerLines = Math.max(1, Math.min(2, font.split(banner, probeWidth).size()));
        }
        layout = RumourLayout.compute(width, height, lineHeight(), bannerLines);
        positionInputWidget();
    }

    private void positionInputWidget() {
        if (inputBox == null || layout == null) {
            return;
        }
        Box box = layout.whisperParts().inputBox();
        inputBox.setX(box.x0() + 5);
        inputBox.setY(box.y0() + Math.max(1, (box.height() - font.lineHeight) / 2));
        inputBox.setWidth(Math.max(1, box.width() - 10));
        inputBox.setHeight(font.lineHeight + 2);
    }

    private void syncInputWidget() {
        if (inputBox == null) {
            return;
        }
        boolean whisperActive = tab == Tab.WHISPER;
        inputBox.setVisible(whisperActive);
        inputBox.setEditable(whisperActive && !awaitingResult);
        if (whisperActive) {
            setFocused(inputBox);
            inputBox.setFocused(true);
        } else {
            inputBox.setFocused(false);
            if (getFocused() == inputBox) {
                setFocused(null);
            }
        }
    }

    private int lineHeight() {
        return font.lineHeight + LINE_GAP;
    }

    private boolean isBlocked() {
        return RumourFormatting.isBlocked(
                open.mutedReason(), open.cooldownRemainingSeconds(), open.activeCount(), open.maxActivePerPlayer());
    }

    private int currentTabCost() {
        return tab == Tab.WHISPER ? open.postCost() : open.spreadCost();
    }

    private Component activeBanner() {
        if (serverFeedback != null) {
            return serverFeedback;
        }
        if (open.mutedReason().isPresent()) {
            String reason = open.mutedReason().get();
            if (reason.isBlank()) {
                return Component.translatableWithFallback(
                        "alina.rumour.muted", "You are muted from leaving or spreading rumours.");
            }
            return Component.translatableWithFallback(
                    "alina.rumour.muted_reason", "You are muted from leaving or spreading rumours: %s", reason);
        }
        if (open.cooldownRemainingSeconds() > 0) {
            return Component.translatableWithFallback(
                    "alina.rumour.screen.cooldown_banner",
                    "On cooldown — you can leave another rumour here in %s.",
                    RumourFormatting.formatDurationSeconds(open.cooldownRemainingSeconds()));
        }
        if (open.activeCount() >= open.maxActivePerPlayer()) {
            return Component.translatableWithFallback(
                    "alina.rumour.screen.cap_banner",
                    "Active cap reached (%s / %s here). Wait for your rumour to fade or be hushed.",
                    open.activeCount(),
                    open.maxActivePerPlayer());
        }
        int cost = currentTabCost();
        if (open.carriedAur() < cost) {
            return Component.translatableWithFallback(
                    "alina.rumour.cannot_afford", "You need %s Aur for that.", cost);
        }
        return null;
    }

    private void selectTab(Tab next) {
        if (tab == next) {
            return;
        }
        tab = next;
        serverFeedback = null;
        relayout();
        syncInputWidget();
    }

    private void setAnonymous(boolean nextAnonymous) {
        anonymous = nextAnonymous;
    }

    private boolean canSubmitWhisper() {
        return RumourFormatting.canWhisper(
                draftBody, open.maxLength(), isBlocked(), awaitingResult, open.carriedAur(), open.postCost());
    }

    private boolean canSubmitSpread() {
        return RumourFormatting.canSpread(
                selectedRemembered().isPresent(), isBlocked(), awaitingResult, open.carriedAur(), open.spreadCost());
    }

    private Optional<RememberedRumourView> selectedRemembered() {
        if (selectedRememberedId == null) {
            return Optional.empty();
        }
        for (RememberedRumourView view : open.rememberedRumours()) {
            if (view.rumourId().equals(selectedRememberedId)) {
                return Optional.of(view);
            }
        }
        return Optional.empty();
    }

    private void submitWhisper() {
        if (!canSubmitWhisper() || !ClientPlayNetworking.canSend(RumourPostPayload.TYPE)) {
            return;
        }
        String wireBody = draftBody.length() > RumourPostPayload.MAX_WIRE_BODY_LENGTH
                ? draftBody.substring(0, RumourPostPayload.MAX_WIRE_BODY_LENGTH)
                : draftBody;
        awaitingResult = true;
        serverFeedback = null;
        syncInputWidget();
        ClientPlayNetworking.send(new RumourPostPayload(open.sessionId(), wireBody, anonymous));
    }

    private void submitSpread() {
        Optional<RememberedRumourView> chosen = selectedRemembered();
        if (chosen.isEmpty() || !canSubmitSpread() || !ClientPlayNetworking.canSend(RumourSpreadPayload.TYPE)) {
            return;
        }
        awaitingResult = true;
        serverFeedback = null;
        ClientPlayNetworking.send(new RumourSpreadPayload(open.sessionId(), chosen.get().rumourId(), anonymous));
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        minecraft.gui.hud.extractDeferredSubtitles();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        controls.clear();
        if (layout == null) {
            return;
        }

        // Outer vault frame with crisp square hairline border
        Box panel = layout.panel();
        fill(graphics, panel, VAULT);
        drawBorder(graphics, panel, HAIRLINE_STRONG);

        drawHeader(graphics, mouseX, mouseY);
        drawTabs(graphics, mouseX, mouseY);
        drawBanner(graphics);

        if (tab == Tab.WHISPER) {
            drawWhisperTab(graphics, mouseX, mouseY, partialTick);
        } else {
            drawSpreadTab(graphics, mouseX, mouseY);
        }

        drawFooter(graphics, mouseX, mouseY);
    }

    private void drawHeader(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Box header = layout.header();
        fill(graphics, header, DUSK_RAISED);
        graphics.fill(header.x0(), header.y1() - 1, header.x1(), header.y1(), HAIRLINE);

        Box close = layout.closeButton();
        Component aurText = Component.translatableWithFallback(
                "alina.rumour.screen.aur_carried", "%s Aur", open.carriedAur());
        int aurWidth = font.width(aurText);
        int aurX = close.x0() - 8 - aurWidth;
        int textY = header.y0() + (header.height() - font.lineHeight) / 2;

        Box titleBox = new Box(header.x0() + RumourLayout.PADDING_X, textY, Math.max(header.x0() + RumourLayout.PADDING_X, aurX - 6), textY + font.lineHeight);
        drawTruncated(graphics, Component.literal(open.circuitLabel()), titleBox, BONE);
        graphics.text(font, aurText, aurX, textY, GILT);

        boolean closeHovered = close.contains(mouseX, mouseY);
        fill(graphics, close, closeHovered ? DUSK_HOVER : VAULT_DEEP);
        drawBorder(graphics, close, closeHovered ? HAIRLINE_GILT : HAIRLINE_STRONG);
        drawCentered(
                graphics,
                Component.translatableWithFallback("alina.rumour.screen.close", "×"),
                close,
                closeHovered ? BONE : SANDSTONE);
        controls.add(new Control(close, true, this::onClose));
    }

    private void drawTabs(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        drawTab(
                graphics,
                layout.whisperTab(),
                Component.translatableWithFallback("alina.rumour.screen.tab.whisper", "Whisper a rumour"),
                tab == Tab.WHISPER,
                mouseX,
                mouseY,
                () -> selectTab(Tab.WHISPER));

        int rememberedCount = open.rememberedRumours().size();
        Component spreadLabel = rememberedCount > 0
                ? Component.translatableWithFallback(
                        "alina.rumour.screen.tab.spread_count", "Spread a rumour (%s)", rememberedCount)
                : Component.translatableWithFallback("alina.rumour.screen.tab.spread", "Spread a rumour");
        drawTab(
                graphics,
                layout.spreadTab(),
                spreadLabel,
                tab == Tab.SPREAD,
                mouseX,
                mouseY,
                () -> selectTab(Tab.SPREAD));

        // Vertical hairline divider between tabs
        int dividerX = layout.spreadTab().x0();
        graphics.fill(dividerX, layout.spreadTab().y0(), dividerX + 1, layout.spreadTab().y1(), HAIRLINE);
    }

    private void drawTab(
            GuiGraphicsExtractor graphics,
            Box box,
            Component label,
            boolean active,
            int mouseX,
            int mouseY,
            ClickAction action) {
        boolean hovered = !active && box.contains(mouseX, mouseY);
        fill(graphics, box, active ? DUSK_RAISED : (hovered ? DUSK_HOVER : VAULT));
        graphics.fill(box.x0(), box.y1() - 1, box.x1(), box.y1(), active ? GILT : HAIRLINE);
        if (active) {
            graphics.fill(box.x0(), box.y1() - 2, box.x1(), box.y1(), GILT);
        }
        int color = active ? BONE : (hovered ? SANDSTONE : ASH);
        drawCentered(graphics, label, box, color);
        controls.add(new Control(box, true, action));
    }

    private void drawBanner(GuiGraphicsExtractor graphics) {
        Component banner = activeBanner();
        Box box = layout.banner();
        if (banner == null || box.isEmpty()) {
            return;
        }
        fill(graphics, box, DUSK_RAISED);
        drawBorder(graphics, box, MIASMA_DEEP);
        graphics.fill(box.x0(), box.y0(), box.x0() + 2, box.y1(), MIASMA);

        Box textBox = new Box(box.x0() + 7, box.y0() + 3, box.x1() - 5, box.y1() - 2);
        drawWrapped(graphics, banner, textBox, MIASMA);
    }

    private void drawWhisperTab(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        WhisperParts parts = layout.whisperParts();

        // Label + live character counter
        String cleaned = RumourFormatting.cleanedBody(draftBody);
        int len = cleaned.length();
        int max = open.maxLength();
        Component counter = Component.translatableWithFallback("alina.rumour.screen.char_count", "%s / %s", len, max);
        int counterWidth = font.width(counter);
        int counterColor = len > max ? MIASMA : (len >= Math.max(1, max - 16) ? GILT : ASH);
        Box labelBox = new Box(
                parts.inputLabel().x0(),
                parts.inputLabel().y0(),
                Math.max(parts.inputLabel().x0(), parts.inputLabel().x1() - counterWidth - 6),
                parts.inputLabel().y1());
        drawTruncated(
                graphics,
                Component.translatableWithFallback("alina.rumour.screen.whisper_label", "Your whisper"),
                labelBox,
                SANDSTONE);
        graphics.text(font, counter, parts.inputLabel().x1() - counterWidth, parts.inputLabel().y0(), counterColor);

        // Recessed square input box + EditBox text
        Box box = parts.inputBox();
        boolean focused = inputBox != null && inputBox.isFocused();
        fill(graphics, box, VAULT_DEEP);
        drawBorder(graphics, box, len > max ? MIASMA : (focused ? HAIRLINE_GILT : HAIRLINE_STRONG));
        if (inputBox != null) {
            inputBox.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }

        // Live formatting-stripped note or quiet plain-text hint
        if (RumourFormatting.hasFormattingCodes(draftBody)) {
            Component note = Component.translatableWithFallback(
                    "alina.rumour.screen.formatting_stripped",
                    "Formatting codes (& / §) will be stripped: \"%s\"",
                    cleaned);
            drawWrapped(graphics, note, parts.inputNote(), MIASMA);
        } else {
            Component note = Component.translatableWithFallback(
                    "alina.rumour.screen.plain_note",
                    "Plain text only. Rumours fade after their time passes.");
            drawWrapped(graphics, note, parts.inputNote(), ASH);
        }

        drawAttributionSection(
                graphics,
                mouseX,
                mouseY,
                parts.attributionLabel(),
                parts.signedButton(),
                parts.anonymousButton(),
                parts.attributionHint());
    }

    private void drawSpreadTab(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        SpreadParts parts = layout.spreadParts();

        drawTruncated(
                graphics,
                Component.translatableWithFallback("alina.rumour.screen.spread_label", "Remembered rumours"),
                parts.listLabel(),
                SANDSTONE);

        Box listBox = parts.listBox();
        fill(graphics, listBox, VAULT_DEEP);
        drawBorder(graphics, listBox, HAIRLINE);

        List<RememberedRumourView> remembered = open.rememberedRumours();
        if (remembered.isEmpty()) {
            Box emptyBox = new Box(listBox.x0() + 8, listBox.y0() + 8, listBox.x1() - 8, listBox.y1() - 6);
            drawWrapped(
                    graphics,
                    Component.translatableWithFallback(
                            "alina.rumour.screen.spread_empty",
                            "You have no remembered rumours eligible for this board. Listen to a rumour elsewhere and choose \"Remember this\" to carry it here."),
                    emptyBox,
                    ASH);
        } else {
            int visible = RumourLayout.visibleRows(listBox);
            listScroll = RumourLayout.clampScroll(listScroll, remembered.size(), visible);
            for (int i = listScroll; i < Math.min(remembered.size(), listScroll + visible); i++) {
                RememberedRumourView entry = remembered.get(i);
                Box row = RumourLayout.row(listBox, i - listScroll);
                boolean selected = entry.rumourId().equals(selectedRememberedId);
                boolean hovered = row.contains(mouseX, mouseY);

                fill(graphics, row, selected ? DUSK_RAISED : (hovered ? DUSK_HOVER : VAULT));
                drawBorder(graphics, row, selected ? HAIRLINE_GILT : HAIRLINE);
                if (selected) {
                    graphics.fill(row.x0(), row.y0(), row.x0() + 2, row.y1(), GILT);
                }

                int textLeft = row.x0() + 5;
                int textRight = row.x1() - 4;
                Box bodyLine = new Box(textLeft, row.y0() + 2, textRight, row.y0() + 2 + font.lineHeight);
                Box metaLine = new Box(
                        textLeft,
                        row.y0() + 3 + font.lineHeight,
                        textRight,
                        row.y0() + 3 + 2 * font.lineHeight);

                Component quote = Component.literal("\"" + entry.body() + "\"");
                drawTruncated(graphics, quote, bodyLine, selected ? BONE : SANDSTONE);

                String ttl = RumourFormatting.formatDurationSeconds(entry.remainingSeconds());
                Component meta = entry.hopCount() > 0
                        ? Component.translatableWithFallback(
                                "alina.rumour.screen.row_meta_spread",
                                "%s · Spread ×%s · %s left",
                                entry.originLabel(),
                                entry.hopCount(),
                                ttl)
                        : Component.translatableWithFallback(
                                "alina.rumour.screen.row_meta_origin",
                                "%s · %s left",
                                entry.originLabel(),
                                ttl);
                drawTruncated(graphics, meta, metaLine, ASH);

                if (hovered && font.width(quote) > bodyLine.width()) {
                    graphics.setTooltipForNextFrame(font, List.of(quote, meta), Optional.empty(), mouseX, mouseY);
                }
                controls.add(new Control(row, true, () -> selectedRememberedId = entry.rumourId()));
            }
            RumourLayout.scrollThumb(listBox, listScroll, remembered.size(), visible)
                    .ifPresent(thumb -> fill(graphics, thumb, HAIRLINE_STRONG));
        }

        drawAttributionSection(
                graphics,
                mouseX,
                mouseY,
                parts.attributionLabel(),
                parts.signedButton(),
                parts.anonymousButton(),
                parts.attributionHint());
    }

    private void drawAttributionSection(
            GuiGraphicsExtractor graphics,
            int mouseX,
            int mouseY,
            Box labelBox,
            Box signedBox,
            Box anonBox,
            Box hintBox) {
        drawTruncated(
                graphics,
                Component.translatableWithFallback("alina.rumour.screen.attribution", "Attribution"),
                labelBox,
                SANDSTONE);

        Component signedLabel = Component.translatableWithFallback(
                "alina.rumour.screen.signed", "Signed: %s", open.resolvedPlayerName());
        drawToggleButton(graphics, signedBox, signedLabel, !anonymous, mouseX, mouseY, () -> setAnonymous(false));

        Component anonLabel = Component.translatableWithFallback(
                "alina.rumour.screen.anonymous", "Anonymous: %s", open.anonymousLabel());
        drawToggleButton(graphics, anonBox, anonLabel, anonymous, mouseX, mouseY, () -> setAnonymous(true));

        Component hint = anonymous
                ? Component.translatableWithFallback(
                        "alina.rumour.screen.anonymous_hint",
                        "Players see \"%s\". Staff can still audit authors for moderation.",
                        open.anonymousLabel())
                : Component.translatableWithFallback(
                        "alina.rumour.screen.signed_hint",
                        "Shown to players under your name (%s).",
                        open.resolvedPlayerName());
        drawWrapped(graphics, hint, hintBox, ASH);
    }

    private void drawToggleButton(
            GuiGraphicsExtractor graphics,
            Box box,
            Component label,
            boolean selected,
            int mouseX,
            int mouseY,
            ClickAction action) {
        boolean hovered = !awaitingResult && box.contains(mouseX, mouseY);
        fill(graphics, box, selected ? DUSK_RAISED : (hovered ? DUSK_HOVER : VAULT_DEEP));
        drawBorder(graphics, box, selected ? HAIRLINE_GILT : (hovered ? HAIRLINE_GILT : HAIRLINE_STRONG));
        if (selected) {
            graphics.fill(box.x0(), box.y0(), box.x0() + 2, box.y1(), GILT);
        }
        int color = selected ? GILT : (hovered ? BONE : SANDSTONE);
        drawCentered(graphics, label, box, color);
        controls.add(new Control(box, !awaitingResult, action));
    }

    private void drawFooter(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Box footer = layout.footer();
        fill(graphics, footer, DUSK_RAISED);
        graphics.fill(footer.x0(), footer.y0(), footer.x1(), footer.y0() + 1, HAIRLINE);

        int cost = currentTabCost();
        Component costLabel;
        int costColor;
        if (cost <= 0) {
            costLabel = Component.translatableWithFallback("alina.rumour.screen.cost_free", "Fee: Free");
            costColor = SANDSTONE;
        } else if (open.carriedAur() < cost) {
            costLabel = Component.translatableWithFallback(
                    "alina.rumour.screen.cost_short", "Fee: %s Aur (need %s more)", cost, cost - open.carriedAur());
            costColor = MIASMA;
        } else {
            costLabel = Component.translatableWithFallback("alina.rumour.screen.cost_aur", "Fee: %s Aur", cost);
            costColor = GILT;
        }
        int costY = footer.y0() + (footer.height() - font.lineHeight) / 2;
        drawTruncated(
                graphics,
                costLabel,
                new Box(layout.costArea().x0(), costY, layout.costArea().x1(), costY + font.lineHeight),
                costColor);

        // Secondary Cancel button
        Box cancelBox = layout.cancelButton();
        boolean cancelHovered = cancelBox.contains(mouseX, mouseY);
        fill(graphics, cancelBox, cancelHovered ? DUSK_HOVER : VAULT_DEEP);
        drawBorder(graphics, cancelBox, cancelHovered ? HAIRLINE_GILT : HAIRLINE_STRONG);
        drawCentered(
                graphics,
                Component.translatableWithFallback("alina.rumour.screen.cancel", "Cancel"),
                cancelBox,
                cancelHovered ? BONE : SANDSTONE);
        controls.add(new Control(cancelBox, true, this::onClose));

        // Primary filled gilt action button (the single filled gilt button in this view)
        Box submitBox = layout.submitButton();
        boolean whisper = tab == Tab.WHISPER;
        boolean enabled = whisper ? canSubmitWhisper() : canSubmitSpread();
        boolean submitHovered = enabled && submitBox.contains(mouseX, mouseY);
        Component submitLabel;
        if (awaitingResult) {
            submitLabel = Component.translatableWithFallback("alina.rumour.screen.sending", "Sending...");
        } else if (whisper) {
            submitLabel = Component.translatableWithFallback("alina.rumour.screen.submit_whisper", "Whisper rumour");
        } else {
            submitLabel = Component.translatableWithFallback("alina.rumour.screen.submit_spread", "Spread rumour");
        }

        if (enabled) {
            fill(graphics, submitBox, submitHovered ? GILT_BRIGHT : GILT);
            drawCentered(graphics, submitLabel, submitBox, VAULT_DEEP, false);
        } else {
            fill(graphics, submitBox, DISABLED_FILL);
            drawBorder(graphics, submitBox, HAIRLINE);
            drawCentered(graphics, submitLabel, submitBox, ASH);
        }
        controls.add(new Control(submitBox, enabled, whisper ? this::submitWhisper : this::submitSpread));
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (tab == Tab.WHISPER && inputBox != null && inputBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                submitWhisper();
                return true;
            }
            if (key == GLFW.GLFW_KEY_TAB) {
                selectTab(Tab.SPREAD);
                return true;
            }
            if (inputBox.keyPressed(event) || inputBox.canConsumeInput()) {
                return true;
            }
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            selectTab(tab == Tab.WHISPER ? Tab.SPREAD : Tab.WHISPER);
            return true;
        }
        if (tab == Tab.SPREAD && !open.rememberedRumours().isEmpty()) {
            if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
                moveSpreadSelection(key == GLFW.GLFW_KEY_UP ? -1 : 1);
                return true;
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                submitSpread();
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (tab == Tab.WHISPER && inputBox != null && inputBox.isFocused()) {
            return inputBox.charTyped(event);
        }
        return super.charTyped(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT && layout != null) {
            if (tab == Tab.WHISPER && inputBox != null && layout.whisperParts().inputBox().contains(event.x(), event.y())) {
                setFocused(inputBox);
                inputBox.setFocused(true);
                inputBox.mouseClicked(event, doubleClick);
                return true;
            }
            for (Control control : controls) {
                if (control.box().contains(event.x(), event.y())) {
                    if (control.enabled()) {
                        control.action().run();
                    }
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (tab == Tab.SPREAD && scrollY != 0.0 && layout != null) {
            int visible = RumourLayout.visibleRows(layout.spreadParts().listBox());
            int total = open.rememberedRumours().size();
            if (total > visible) {
                listScroll = RumourLayout.clampScroll(listScroll + (scrollY > 0.0 ? -1 : 1), total, visible);
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void moveSpreadSelection(int delta) {
        List<RememberedRumourView> list = open.rememberedRumours();
        if (list.isEmpty()) {
            return;
        }
        int currentIndex = 0;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).rumourId().equals(selectedRememberedId)) {
                currentIndex = i;
                break;
            }
        }
        int nextIndex = Math.clamp(currentIndex + delta, 0, list.size() - 1);
        selectedRememberedId = list.get(nextIndex).rumourId();
        if (layout != null) {
            int visible = RumourLayout.visibleRows(layout.spreadParts().listBox());
            if (nextIndex < listScroll) {
                listScroll = nextIndex;
            } else if (visible > 0 && nextIndex >= listScroll + visible) {
                listScroll = nextIndex - visible + 1;
            }
            listScroll = RumourLayout.clampScroll(listScroll, list.size(), visible);
        }
    }

    @Override
    public void onClose() {
        if (!closedSent) {
            closedSent = true;
            if (ClientPlayNetworking.canSend(RumourClosePayload.TYPE)) {
                ClientPlayNetworking.send(new RumourClosePayload(open.sessionId()));
            }
        }
        Minecraft.getInstance().gui.setScreen(null);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void drawTruncated(GuiGraphicsExtractor graphics, Component text, Box box, int color) {
        if (box.width() <= 0 || box.height() <= 0) {
            return;
        }
        if (font.width(text) <= box.width()) {
            graphics.text(font, text, box.x0(), box.y0(), color);
            return;
        }
        String ellipsis = "…";
        int maxTextWidth = Math.max(0, box.width() - font.width(ellipsis));
        String cut = font.plainSubstrByWidth(text.getString(), maxTextWidth);
        graphics.text(font, cut + ellipsis, box.x0(), box.y0(), color);
    }

    private void drawCentered(GuiGraphicsExtractor graphics, Component text, Box box, int color) {
        drawCentered(graphics, text, box, color, true);
    }

    private void drawCentered(GuiGraphicsExtractor graphics, Component text, Box box, int color, boolean shadow) {
        if (box.width() <= 0 || box.height() <= 0) {
            return;
        }
        String display = text.getString();
        int maxWidth = Math.max(0, box.width() - 6);
        if (font.width(display) > maxWidth) {
            String ellipsis = "…";
            display = font.plainSubstrByWidth(display, Math.max(0, maxWidth - font.width(ellipsis))) + ellipsis;
        }
        int textX = box.x0() + (box.width() - font.width(display)) / 2;
        int textY = box.y0() + (box.height() - font.lineHeight + 1) / 2;
        graphics.text(font, display, textX, textY, color, shadow);
    }

    private void drawWrapped(GuiGraphicsExtractor graphics, Component text, Box box, int color) {
        if (box.width() <= 0 || box.height() <= 0) {
            return;
        }
        int y = box.y0();
        for (FormattedCharSequence line : font.split(text, Math.max(1, box.width()))) {
            if (y + font.lineHeight > box.y1()) {
                break;
            }
            graphics.text(font, line, box.x0(), y, color);
            y += lineHeight();
        }
    }

    private static void fill(GuiGraphicsExtractor graphics, Box box, int color) {
        if (!box.isEmpty()) {
            graphics.fill(box.x0(), box.y0(), box.x1(), box.y1(), color);
        }
    }

    private static void drawBorder(GuiGraphicsExtractor graphics, Box box, int color) {
        if (box.isEmpty()) {
            return;
        }
        graphics.fill(box.x0(), box.y0(), box.x1(), box.y0() + 1, color);
        graphics.fill(box.x0(), box.y1() - 1, box.x1(), box.y1(), color);
        graphics.fill(box.x0(), box.y0(), box.x0() + 1, box.y1(), color);
        graphics.fill(box.x1() - 1, box.y0(), box.x1(), box.y1(), color);
    }
}
