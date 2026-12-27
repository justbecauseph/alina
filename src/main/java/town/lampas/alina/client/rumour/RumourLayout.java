package town.lampas.alina.client.rumour;

import java.util.Optional;

/**
 * Pure geometry for {@link LeaveRumourScreen}, in GUI pixels. Keeps all rectangles deterministic and unit-testable
 * without touching {@code net.minecraft.client.*}.
 */
record RumourLayout(
        Box panel,
        Box header,
        Box closeButton,
        Box whisperTab,
        Box spreadTab,
        Box body,
        Box banner,
        Box content,
        Box footer,
        Box costArea,
        Box cancelButton,
        Box submitButton,
        int lineHeight) {

    static final int MARGIN = 8;
    static final int MAX_PANEL_WIDTH = 380;
    static final int MAX_PANEL_HEIGHT = 258;
    static final int HEADER_HEIGHT = 22;
    static final int TAB_HEIGHT = 20;
    static final int FOOTER_HEIGHT = 30;
    static final int PADDING_X = 10;
    static final int PADDING_Y = 8;
    static final int GAP = 6;
    static final int SMALL_GAP = 3;
    static final int INPUT_HEIGHT = 20;
    static final int BUTTON_HEIGHT = 18;
    static final int CLOSE_SIZE = 16;
    static final int SUBMIT_WIDTH = 108;
    static final int CANCEL_WIDTH = 56;
    static final int ROW_HEIGHT = 24;
    static final int LIST_INSET = 2;
    static final int SCROLL_THUMB_WIDTH = 2;
    static final int MIN_SCROLL_THUMB = 6;

    /** Rectangle in GUI pixels: left/top inclusive, right/bottom exclusive. */
    record Box(int x0, int y0, int x1, int y1) {
        int width() {
            return x1 - x0;
        }

        int height() {
            return y1 - y0;
        }

        boolean isEmpty() {
            return width() <= 0 || height() <= 0;
        }

        boolean contains(double x, double y) {
            return x >= x0 && x < x1 && y >= y0 && y < y1;
        }
    }

    /** Controls inside the "Whisper a rumour" tab. */
    record WhisperParts(
            Box inputLabel,
            Box inputBox,
            Box inputNote,
            Box attributionLabel,
            Box signedButton,
            Box anonymousButton,
            Box attributionHint) {}

    /** Controls inside the "Spread a rumour" tab. */
    record SpreadParts(
            Box listLabel,
            Box listBox,
            Box attributionLabel,
            Box signedButton,
            Box anonymousButton,
            Box attributionHint) {}

    static RumourLayout compute(int screenWidth, int screenHeight, int lineHeight, int bannerLines) {
        int panelWidth = Math.max(1, Math.min(screenWidth - 2 * MARGIN, MAX_PANEL_WIDTH));
        int panelHeight = Math.max(1, Math.min(screenHeight - 2 * MARGIN, MAX_PANEL_HEIGHT));
        int left = (screenWidth - panelWidth) / 2;
        int top = (screenHeight - panelHeight) / 2;
        int right = left + panelWidth;
        int bottom = top + panelHeight;

        Box panel = new Box(left, top, right, bottom);
        Box header = sized(left, top, panelWidth, HEADER_HEIGHT);
        Box closeButton = sized(right - 4 - CLOSE_SIZE, top + (HEADER_HEIGHT - CLOSE_SIZE) / 2, CLOSE_SIZE, CLOSE_SIZE);

        int tabTop = header.y1();
        int halfWidth = panelWidth / 2;
        Box whisperTab = sized(left, tabTop, halfWidth, TAB_HEIGHT);
        Box spreadTab = sized(left + halfWidth, tabTop, panelWidth - halfWidth, TAB_HEIGHT);

        Box footer = new Box(left, bottom - FOOTER_HEIGHT, right, bottom);
        int footerInnerWidth = Math.max(0, panelWidth - 2 * PADDING_X);
        int submitWidth = Math.min(SUBMIT_WIDTH, Math.max(60, footerInnerWidth / 2));
        int cancelWidth = Math.min(CANCEL_WIDTH, Math.max(40, footerInnerWidth - submitWidth - GAP));
        int buttonY = footer.y0() + (FOOTER_HEIGHT - BUTTON_HEIGHT) / 2;
        Box submitButton = sized(right - PADDING_X - submitWidth, buttonY, submitWidth, BUTTON_HEIGHT);
        Box cancelButton = sized(submitButton.x0() - GAP - cancelWidth, buttonY, cancelWidth, BUTTON_HEIGHT);
        Box costArea = new Box(left + PADDING_X, footer.y0() + 2, Math.max(left + PADDING_X, cancelButton.x0() - GAP), footer.y1() - 2);

        Box body = new Box(left + PADDING_X, spreadTab.y1() + PADDING_Y, right - PADDING_X, Math.max(spreadTab.y1() + PADDING_Y, footer.y0() - PADDING_Y));

        Box banner;
        int contentTop;
        if (bannerLines > 0) {
            int clampedLines = Math.min(bannerLines, 2);
            int bannerHeight = Math.max(18, clampedLines * lineHeight + 6);
            banner = sized(body.x0(), body.y0(), body.width(), Math.min(bannerHeight, body.height()));
            contentTop = Math.min(body.y1(), banner.y1() + GAP);
        } else {
            banner = sized(body.x0(), body.y0(), body.width(), 0);
            contentTop = body.y0();
        }
        Box content = new Box(body.x0(), contentTop, body.x1(), body.y1());

        return new RumourLayout(
                panel,
                header,
                closeButton,
                whisperTab,
                spreadTab,
                body,
                banner,
                content,
                footer,
                costArea,
                cancelButton,
                submitButton,
                lineHeight);
    }

    WhisperParts whisperParts() {
        int x0 = content.x0();
        int width = content.width();
        int y = content.y0();

        Box inputLabel = sized(x0, y, width, lineHeight);
        y = inputLabel.y1() + SMALL_GAP;

        Box inputBox = sized(x0, y, width, INPUT_HEIGHT);
        y = inputBox.y1() + SMALL_GAP;

        int attributionHeight = lineHeight + SMALL_GAP + BUTTON_HEIGHT + SMALL_GAP + lineHeight * 2;
        int availableForNote = Math.max(lineHeight, content.y1() - y - attributionHeight - GAP);
        int noteHeight = Math.min(availableForNote, lineHeight * 2);
        Box inputNote = sized(x0, y, width, noteHeight);
        y = inputNote.y1() + GAP;

        Box attributionLabel = sized(x0, y, width, lineHeight);
        y = attributionLabel.y1() + SMALL_GAP;

        int toggleWidth = Math.max(1, (width - GAP) / 2);
        Box signedButton = sized(x0, y, toggleWidth, BUTTON_HEIGHT);
        Box anonymousButton = sized(x0 + toggleWidth + GAP, y, Math.max(1, width - toggleWidth - GAP), BUTTON_HEIGHT);
        y = signedButton.y1() + SMALL_GAP;

        Box attributionHint = new Box(x0, y, content.x1(), Math.max(y, content.y1()));
        return new WhisperParts(
                inputLabel, inputBox, inputNote, attributionLabel, signedButton, anonymousButton, attributionHint);
    }

    SpreadParts spreadParts() {
        int x0 = content.x0();
        int width = content.width();

        int hintHeight = lineHeight * 2;
        int bottomBlockHeight = lineHeight + SMALL_GAP + BUTTON_HEIGHT + SMALL_GAP + hintHeight;
        int attrTop = Math.max(content.y0() + lineHeight + ROW_HEIGHT + 2 * LIST_INSET + GAP, content.y1() - bottomBlockHeight);

        Box listLabel = sized(x0, content.y0(), width, lineHeight);
        int listTop = listLabel.y1() + SMALL_GAP;
        int listBottom = Math.max(listTop, attrTop - GAP);
        Box listBox = new Box(x0, listTop, content.x1(), listBottom);

        Box attributionLabel = sized(x0, attrTop, width, lineHeight);
        int toggleY = attributionLabel.y1() + SMALL_GAP;
        int toggleWidth = Math.max(1, (width - GAP) / 2);
        Box signedButton = sized(x0, toggleY, toggleWidth, BUTTON_HEIGHT);
        Box anonymousButton = sized(x0 + toggleWidth + GAP, toggleY, Math.max(1, width - toggleWidth - GAP), BUTTON_HEIGHT);
        int hintY = signedButton.y1() + SMALL_GAP;
        Box attributionHint = new Box(x0, hintY, content.x1(), Math.max(hintY, content.y1()));

        return new SpreadParts(listLabel, listBox, attributionLabel, signedButton, anonymousButton, attributionHint);
    }

    static int visibleRows(Box listBox) {
        return Math.max(0, (listBox.height() - 2 * LIST_INSET) / ROW_HEIGHT);
    }

    static Box row(Box listBox, int visibleIndex) {
        int x0 = listBox.x0() + LIST_INSET;
        int y0 = listBox.y0() + LIST_INSET + visibleIndex * ROW_HEIGHT;
        int width = Math.max(0, listBox.width() - 2 * LIST_INSET - SCROLL_THUMB_WIDTH - 2);
        return sized(x0, y0, width, ROW_HEIGHT - 1);
    }

    static Optional<Box> scrollThumb(Box listBox, int scroll, int total, int visible) {
        if (visible <= 0 || total <= visible) {
            return Optional.empty();
        }
        int trackTop = listBox.y0() + LIST_INSET;
        int trackHeight = Math.max(MIN_SCROLL_THUMB, visible * ROW_HEIGHT - 1);
        int thumbHeight = Math.clamp(trackHeight * visible / total, MIN_SCROLL_THUMB, trackHeight);
        int maxScroll = total - visible;
        int thumbTop = trackTop + (trackHeight - thumbHeight) * Math.clamp(scroll, 0, maxScroll) / maxScroll;
        int x1 = listBox.x1() - 1;
        return Optional.of(new Box(x1 - SCROLL_THUMB_WIDTH, thumbTop, x1, thumbTop + thumbHeight));
    }

    static int clampScroll(int scroll, int total, int visible) {
        if (visible <= 0 || total <= visible) {
            return 0;
        }
        return Math.clamp(scroll, 0, total - visible);
    }

    private static Box sized(int x, int y, int width, int height) {
        return new Box(x, y, x + Math.max(0, width), y + Math.max(0, height));
    }
}
