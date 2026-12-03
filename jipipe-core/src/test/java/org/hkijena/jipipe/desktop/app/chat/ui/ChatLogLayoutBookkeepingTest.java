/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichwein-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.desktop.app.chat.ui;

import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.*;
import java.awt.*;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the chat host's grid bookkeeping (#1423).
 * <p>
 * The reported bug was a transcript that grew a blank band and then scrolled
 * entirely out of view. The bookkeeping that keeps rows from stacking in one
 * grid row (and the layout mark that gets a re-measured row laid out again)
 * are covered here because both defects are invisible to a plain "is the
 * component there" check.
 * <p>
 * The rows are constructed directly (creating Swing components headless is
 * fine; the tests assert the bookkeeping, not painting), following the
 * existing chat UI tests.
 */
class ChatLogLayoutBookkeepingTest {

    @BeforeAll
    static void headless() {
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void workingRowIsRestampedToTheLastGridRowOnEverySync() {
        // The working row is the last row of the transcript: its grid row must
        // never be an occupied one (two components in one grid row are laid
        // out stacked, the row's height being their MAXIMUM, not the sum - the
        // form's preferred height then under-reports and the viewport scrolls
        // the content out of view).
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.NONE);
        JPanel contentPanel = formPanel.getContentPanel();
        formPanel.addWideToForm(new JPanel());
        formPanel.addWideToForm(new JPanel());
        JComponent workingRow = new JPanel();

        JIPipeDesktopAcpChatLogUI.stampAsLastRow(formPanel, workingRow);
        assertEquals(2, gridy(contentPanel, workingRow));

        // Rows appended afterwards leave the working row's stamp behind: a
        // re-sync moves it to the last grid row again, and its grid row is
        // free (no other component claims it).
        formPanel.addWideToForm(new JPanel());
        formPanel.addWideToForm(new JPanel());
        JIPipeDesktopAcpChatLogUI.stampAsLastRow(formPanel, workingRow);
        int stamped = gridy(contentPanel, workingRow);
        assertTrue(stamped > 0);
        // The stamped grid row is free: no other component shares it (a shared
        // grid row would stack the components instead of following them).
        assertEquals(0, countGridy(contentPanel, workingRow, stamped));
    }

    @Test
    void showEarlierControlIsStampedToTheFirstGridRow() {
        // The control sits above the transcript, at grid row 0: the row the
        // front trim leaves free. Stamping it there keeps it above every
        // rendered row and leaves no empty grid row in between.
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.NONE);
        JPanel contentPanel = formPanel.getContentPanel();
        JComponent showEarlier = new JButton("Show earlier");

        JIPipeDesktopAcpChatLogUI.stampAsFirstRow(formPanel, showEarlier);
        JComponent firstRow = formPanel.addWideToForm(new JPanel());
        formPanel.addWideToForm(new JPanel());

        assertEquals(0, gridy(contentPanel, showEarlier));
        assertTrue(gridy(contentPanel, firstRow) > 0);
        assertEquals(showEarlier, contentPanel.getComponent(0));
    }

    @Test
    void remeasuredRowMarksItselfInvalidUnderAnAlreadyInvalidAncestor() {
        // The freeze mechanism: an ancestor is already invalid (a pending add
        // or remove), so the row's revalidate() propagates nowhere, and the
        // later validation skips the still-valid row (Container.validateTree
        // only descends into invalid children). Marking the row invalid itself
        // is what gets its new height laid out.
        JPanel container = new JPanel(new BorderLayout());
        JPanel row = new JPanel();
        container.add(row);
        container.invalidate(); // a pending layout change, like an add/remove
        assertFalse(container.isValid());

        row.setPreferredSize(new Dimension(100, 400));
        JIPipeDesktopAcpChatLogUI.markRowForLayout(row);

        assertFalse(row.isValid());
        assertFalse(container.isValid());
    }

    @Test
    void midPassRemeasureSurvivesThePass() {
        // The resize freeze mechanism (#1423): the row's body is resized by
        // the very layout pass that changed its width, and the resize event
        // re-measures the row SYNCHRONOUSLY inside that pass. The pass's exit
        // (Container.validateTree ends with super.validate()) then marks the
        // re-invalidated row VALID again, absorbing the invalidation, and the
        // validation the revalidate scheduled is a no-op because its root is
        // already valid. Without a follow-up mark, the row keeps its old
        // height until some unrelated resize happens to re-run the pass.
        JPanel container = new JPanel(new GridBagLayout());
        JPanel row = new JPanel();
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = 0;
        g.gridwidth = 2;
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        container.add(row, g);
        row.setPreferredSize(new Dimension(100, 50));
        container.setSize(100, 50);
        container.validate(); // one pass: the row is valid, at its old height
        assertEquals(50, row.getHeight());

        // A re-measure lands inside a layout pass: the pin grows, and the
        // pass's exit marks the row valid again (simulated by the row's own
        // validate()).
        row.setPreferredSize(new Dimension(100, 120));
        JIPipeDesktopAcpChatLogUI.markRowForLayout(row);
        row.validate(); // the in-flight pass finishes and swallows the invalidation
        assertTrue(row.isValid());
        assertEquals(50, row.getHeight(), "the pass laid out the row at its old pin");

        // The deferred revalidate scheduled by markRowForLayout runs after
        // the pass has finished: the row must be invalid again, so the next
        // pass descends into it and applies the new pin.
        SwingUtilities.invokeAndWait(() -> {
        });
        assertFalse(row.isValid(),
                "the row must stay invalid for the next pass (the in-pass mark alone is absorbed by the pass's exit)");

        // The next pass lays the row out at its pin.
        container.setSize(100, 130);
        container.validate();
        container.doLayout();
        assertEquals(120, row.getHeight(), "the row must reach its new pin on the next pass");
    }

    @Test
    void formContentPanelNeverReportsAWiderPreferredWidthThanItHas() {
        // The GridBag trap behind #1423: a container whose preferred WIDTH
        // exceeds its actual width is laid out entirely at its children's
        // MINIMUM heights (see GridBagLayout.ArrangeGrid). One wide row (a
        // long tool argument) therefore collapsed the height of every row in
        // the transcript. The content panel caps its preferred width, so the
        // preferred-height pass always applies.
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.NONE);
        JPanel contentPanel = formPanel.getContentPanel();
        JPanel wideRow = new JPanel();
        wideRow.setPreferredSize(new Dimension(2000, 100));
        formPanel.addWideToForm(wideRow);

        // Before the first layout there is no width to cap to: the wide row's
        // natural width stands (plus the grid insets).
        assertTrue(contentPanel.getPreferredSize().width >= 2000,
                "the natural preferred width must stand before the first layout");

        // Laid out at 400 px: the panel must not claim to need more.
        contentPanel.setSize(400, 5000);
        assertTrue(contentPanel.getPreferredSize().width <= 400,
                "preferred width " + contentPanel.getPreferredSize().width
                        + " exceeds the panel width (GridBag would use minimum heights)");
    }

    @Test
    void frontTrimNeverLetsAnAppendedRowShareAGridRow() {
        // The front trim drops the oldest rows; their grid rows are at the
        // front and are never reused. If the counter dropped with them, the
        // next appended row would land on a surviving row's grid row: two
        // components in one grid row are laid out stacked (the row takes the
        // MAXIMUM of their heights, not the sum), the form's preferred height
        // under-reports, and the viewport scrolls the transcript out of view.
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.NONE);
        JPanel contentPanel = formPanel.getContentPanel();
        for (int i = 0; i < 6; i++) {
            formPanel.addWideToForm(new JPanel());
        }
        for (int i = 0; i < 3; i++) {
            formPanel.removeFirstRow();
        }
        formPanel.addWideToForm(new JPanel());
        JComponent workingRow = new JPanel();
        JIPipeDesktopAcpChatLogUI.stampAsLastRow(formPanel, workingRow);

        Set<Integer> occupied = new HashSet<>();
        for (Component row : contentPanel.getComponents()) {
            assertTrue(occupied.add(gridy(contentPanel, row)),
                    "two components share grid row " + gridy(contentPanel, row));
            assertTrue(gridy(contentPanel, row) < formPanel.getNumRows(),
                    "component sits at or beyond the form's next row");
        }
    }

    private static int gridy(JPanel contentPanel, Component component) {
        Object c = ((GridBagLayout) contentPanel.getLayout()).getConstraints(component);
        return ((GridBagConstraints) c).gridy;
    }

    private static int countGridy(JPanel contentPanel, Component excluded, int gridy) {
        Set<Component> seen = new HashSet<>();
        int count = 0;
        for (Component c : contentPanel.getComponents()) {
            if (c != excluded && gridy(contentPanel, c) == gridy) {
                count++;
            }
            seen.add(c);
        }
        return count;
    }
}