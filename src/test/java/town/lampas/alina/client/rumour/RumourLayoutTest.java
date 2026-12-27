package town.lampas.alina.client.rumour;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import town.lampas.alina.client.rumour.RumourLayout.Box;
import town.lampas.alina.client.rumour.RumourLayout.SpreadParts;
import town.lampas.alina.client.rumour.RumourLayout.WhisperParts;

class RumourLayoutTest {

    @Test
    void panelCentersAndCapsWidthOnLargeScreen() {
        RumourLayout layout = RumourLayout.compute(960, 540, 11, 0);
        assertEquals(RumourLayout.MAX_PANEL_WIDTH, layout.panel().width());
        assertEquals(RumourLayout.MAX_PANEL_HEIGHT, layout.panel().height());
        assertEquals((960 - RumourLayout.MAX_PANEL_WIDTH) / 2, layout.panel().x0());
        assertEquals((540 - RumourLayout.MAX_PANEL_HEIGHT) / 2, layout.panel().y0());
        assertTrue(layout.banner().isEmpty());
    }

    @Test
    void bannerReducesContentTopWithoutOverlap() {
        RumourLayout without = RumourLayout.compute(640, 360, 11, 0);
        RumourLayout with = RumourLayout.compute(640, 360, 11, 2);
        assertFalse(with.banner().isEmpty());
        assertTrue(with.content().y0() > without.content().y0());
        assertTrue(with.banner().y1() <= with.content().y0());
        assertTrue(with.content().y1() <= with.footer().y0());
    }

    @Test
    void whisperPartsStayInsidePanelAtCompactResolution() {
        RumourLayout layout = RumourLayout.compute(427, 240, 11, 1);
        WhisperParts parts = layout.whisperParts();
        assertTrue(parts.inputLabel().y1() <= parts.inputBox().y0());
        assertTrue(parts.inputBox().y1() <= parts.inputNote().y0());
        assertTrue(parts.inputNote().y1() <= parts.attributionLabel().y0());
        assertTrue(parts.attributionLabel().y1() <= parts.signedButton().y0());
        assertTrue(parts.signedButton().x1() < parts.anonymousButton().x0());
        assertTrue(parts.anonymousButton().x1() <= layout.content().x1());
        assertTrue(parts.attributionHint().y1() <= layout.footer().y0());
    }

    @Test
    void spreadPartsKeepListAboveAttributionAndScrollThumbWorks() {
        RumourLayout layout = RumourLayout.compute(640, 360, 11, 0);
        SpreadParts parts = layout.spreadParts();
        assertTrue(parts.listBox().height() >= RumourLayout.ROW_HEIGHT);
        assertTrue(parts.listBox().y1() <= parts.attributionLabel().y0());
        assertTrue(parts.attributionHint().height() >= layout.lineHeight() * 2);

        int visible = RumourLayout.visibleRows(parts.listBox());
        assertTrue(visible >= 1);
        assertEquals(Optional.empty(), RumourLayout.scrollThumb(parts.listBox(), 0, visible, visible));
        Optional<Box> thumb = RumourLayout.scrollThumb(parts.listBox(), 1, visible + 3, visible);
        assertTrue(thumb.isPresent());
        assertTrue(thumb.get().y0() >= parts.listBox().y0());
        assertTrue(thumb.get().y1() <= parts.listBox().y1());
    }

    @Test
    void footerButtonsDoNotOverlapCostArea() {
        RumourLayout layout = RumourLayout.compute(427, 240, 11, 0);
        assertTrue(layout.costArea().x1() <= layout.cancelButton().x0());
        assertTrue(layout.cancelButton().x1() < layout.submitButton().x0());
        assertTrue(layout.submitButton().x1() <= layout.footer().x1());
    }
}
