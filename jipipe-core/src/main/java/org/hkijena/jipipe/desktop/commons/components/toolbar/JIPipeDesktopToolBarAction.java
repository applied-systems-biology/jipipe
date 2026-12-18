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

package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopAnchoredTooltip;
import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import java.awt.*;
import java.awt.Container;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * An item of the {@link JIPipeDesktopToolBar} that wraps one or more buttons.
 * <p>
 * The static factory methods create the managed types of the toolbar: a button, a button with
 * a popup menu, a toggle button, a check box, an icon-only toggle, a combo box, an indicator
 * (non-interactive status control), a labelled control (an inline label plus one control),
 * and a zoom control (a live {@link JIPipeDesktopZoomControlUI}).
 * Existing live controls are wrapped by their matching factory.
 * <p>
 * Every managed control participates in the standard control height
 * ({@link #standardControlHeight()}, measured, never assumed): the icon-bearing buttons are
 * fixed to the app's flat-button convention (25x25, or 25 px tall at the natural width for the
 * menu buttons), every other control shorter than the standard is raised to it, and the row
 * height is the standard plus the row's vertical padding, so every toolbar row is uniform.
 * Controls taller than the standard are not expected because every managed type is in the
 * reference set.
 * <p>
 * Action buttons render icon-only on every surface; the label is carried as data on the
 * wrapper ({@link #getLabel()}) and appears only in menu mode (popup rows). An action created
 * with a null icon falls back to inline text.
 * <p>
 * The component-taking constructors are package-private: the managed factories above are the
 * only way to create an action, and every managed control is either fixed to the flat-button
 * convention or raised to the standard control height, so each toolbar row has a definite
 * height.
 */
public class JIPipeDesktopToolBarAction extends JIPipeDesktopToolBar.Item {

    /**
     * The label of the action, carried as data for the menu-mode surfaces (the collapsed group
     * button, the collapsed-menu popup rows, and the drawer rows). Null when the action has no
     * label of its own (for example the icon toggle); existing-control factories read it from
     * the control's text or tooltip.
     */
    private String label;

    /**
     * The base icon of the action: the icon the button renders without the caret composite,
     * carried as data for the unified menu presentation (the collapsed group button uses the
     * first non-null base icon of its items). Null for controls without an icon (check boxes,
     * existing-control wraps, labelled controls).
     */
    private Icon baseIcon;

    /**
     * The optional refill hook of the action's popup: runs when the action's rows are
     * mirrored into a collapsed-menu or drawer popup, so the mirror is as fresh as the
     * expanded popup (a host that refills its popup only in a show-time listener would
     * otherwise leave a collapsed mirror stale, e.g. the layout menu's template list).
     * The expanded popup itself stays the host's responsibility (its own show-time
     * listener).
     */
    private Runnable popupRefill;

    /**
     * Sets the refill hook run before this action's rows are mirrored into a
     * collapsed-menu or drawer popup, or null to detach it.
     *
     * @param popupRefill the refill runnable, or null
     */
    public void setPopupRefill(Runnable popupRefill) {
        this.popupRefill = popupRefill;
    }

    /**
     * Runs the refill hook if one is attached. Package-private: the popup mirroring in
     * {@link JIPipeDesktopToolBarMenus} calls it before reading the rows.
     */
    void runPopupRefill() {
        if (popupRefill != null) {
            popupRefill.run();
        }
    }

    /**
     * Compares two groups by tier, then by order.
     * Returns negative when the first group sorts before the second one, 0 when they are equal,
     * and positive otherwise. The final tie-break (append order) is handled by the caller's stable sort.
     *
     * @param aTier the tier of the first group
     * @param aOrder the order of the first group within its tier
     * @param bTier the tier of the second group
     * @param bOrder the order of the second group within its tier
     * @return negative, 0, or positive
     */
    public static int compareByTier(Tier aTier, int aOrder, Tier bTier, int bOrder) {
        int byTier = Integer.compare(aTier.ordinal(), bTier.ordinal());
        if (byTier != 0) {
            return byTier;
        }
        return Integer.compare(aOrder, bOrder);
    }

    /**
     * Wraps a single component. Package-private: use the managed factories above, which size
     * the control to the standard control height (fixed to the flat-button convention, or
     * raised to the standard).
     *
     * @param component the component
     */
    JIPipeDesktopToolBarAction(Component component) {
        super(component);
    }

    /**
     * Wraps a single component with a popup menu. Package-private: use the managed factories
     * above, which size the control to the standard control height (fixed to the flat-button
     * convention, or raised to the standard).
     *
     * @param component   the component
     * @param popupMenu   the popup menu
     */
    JIPipeDesktopToolBarAction(Component component, JPopupMenu popupMenu) {
        super(component);
        setPopupMenu(popupMenu);
    }

    /**
     * Wraps several components. Package-private: use the managed factories above, which size
     * the controls to the standard control height (fixed to the flat-button convention, or
     * raised to the standard).
     *
     * @param components the components
     */
    JIPipeDesktopToolBarAction(List<Component> components) {
        super(components);
    }

    /**
     * @return the label of the action, carried as data for the menu-mode surfaces. May be null
     * or blank; the popup rendering then falls back to the button text and tooltip.
     */
    String getLabel() {
        return label;
    }

    /**
     * @return the base icon of the action, or null for controls without an icon. The collapsed
     * group button uses the first non-null base icon of its items for the unified menu
     * presentation.
     */
    Icon getBaseIcon() {
        return baseIcon;
    }

    /**
     * The client-property mark set on an injected title header (the bold label built in the
     * drawer's section-header style). It is what {@link #isTitleHeader(Component)} (and the
     * row mirroring in {@link JIPipeDesktopToolBarMenus}) uses to identify the header, so the
     * show-time stale-header removal and the mirroring never treat it as a host-placed label
     * or row (and never copy it, which would double the title of a mirrored submenu).
     */
    static final String TITLE_HEADER_MARK = "jipipe.toolbar.action.titleHeader";

    /**
     * The show-time title hook this action has registered on its popup, or null when no popup
     * is attached. Kept so {@link #setPopupMenu} can detach the hook it owns on a re-attach or
     * a null detach (M1), and so the re-attach guard can key the hook on the action (M2).
     */
    private TitleHook hook;

    /**
     * Attaches a popup menu to the action and registers the show-time title hook for it. When
     * the popup is shown, the hook ensures it leads with the action's label header (the
     * drawer's section-header style), idempotently and surviving a host that refills the popup
     * on every show. The hook is keyed on the action: re-attaching the same popup for the same
     * action is a no-op, while a popup that carries another action's hook has that hook
     * replaced (a reused popup must title with the new action's label, not the old one's). A
     * null popup detaches it: the hook is removed from the previously attached popup and the
     * title header this action was fronting there is taken down.
     *
     * @param popupMenu the popup menu, or null to detach
     */
    @Override
    public void setPopupMenu(JPopupMenu popupMenu) {
        super.setPopupMenu(popupMenu);
        // Detach the hook this action currently owns, if any: a null detaches it, and a new
        // popup replaces the old one. The old popup drops this action's hook and the title
        // header this action was fronting, so it stops being titled by this action.
        if (hook != null) {
            JPopupMenu owned = hook.popupMenu;
            owned.removeHierarchyListener(hook);
            removeTitleHeaders(owned);
            hook = null;
        }
        if (popupMenu == null) {
            return;
        }
        // A popup reused from another action must not keep the other action's hook (it would
        // title with the wrong label): drop the foreign hook and its header
        for (HierarchyListener listener : popupMenu.getHierarchyListeners()) {
            if (listener instanceof TitleHook) {
                popupMenu.removeHierarchyListener(listener);
            }
        }
        removeTitleHeaders(popupMenu);
        hook = new TitleHook(this, popupMenu);
        popupMenu.addHierarchyListener(hook);
    }

    /**
     * Removes every injected title header (a component marked with {@link #TITLE_HEADER_MARK})
     * from the popup. Used on detach and when taking over a popup another action titled, so a
     * released popup does not keep showing the former action's title.
     *
     * @param popupMenu the popup to strip
     */
    private static void removeTitleHeaders(JPopupMenu popupMenu) {
        for (int i = 0; i < popupMenu.getComponentCount(); i++) {
            Component child = popupMenu.getComponent(i);
            if (isTitleHeader(child)) {
                popupMenu.remove(i);
                i--;
            }
        }
    }

    /**
     * Ensures the popup leads with a fresh header carrying the action's label, then repacks
     * the popup so the header fits inside its bounds. This is the show-time step of the title
     * hook. An action without a label leaves the popup bare (no empty header). Idempotent - a
     * re-show removes the prior header and rebuilds a single fresh one, never duplicating -
     * and refill-safe - a host that removed the header while refilling the rows gets exactly
     * one header back, ahead of the fresh rows.
     *
     * The header is rebuilt fresh on every show (not cached): the label is immutable on the
     * action, so rebuilding is trivial, and it keeps the font metrics current across a
     * look-and-feel or theme switch (the drawer rebuilds per fill and stays fresh, so the
     * button menu does too).
     *
     * @param action    the action owning the popup (its label titles the header)
     * @param popupMenu the popup to title
     */
    static void ensureTitleHeader(JIPipeDesktopToolBarAction action, JPopupMenu popupMenu) {
        String title = action.getLabel();
        if (title == null || title.isBlank()) {
            return; // an icon-only action has no label, so no title header
        }
        JLabel header = JIPipeDesktopToolBarMenus.createTitleHeader(title);
        header.putClientProperty(TITLE_HEADER_MARK, Boolean.TRUE);
        // Drop the header from a prior show (a host refill has usually taken it out already,
        // so this is a no-op in the common case), then front the fresh one
        removeTitleHeaders(popupMenu);
        popupMenu.add(header, 0);
        // The popup packed its container before the header was inserted, so it is one header
        // height too short and the last row paints outside its bounds. Repack the visible
        // container (and, for a heavyweight popup, its window) so the popup never opens
        // shorter than its content - on first show, on re-shows, and on refilling hosts
        repackPopupAfterHeaderInsert(popupMenu);
    }

    /**
     * @param component the candidate
     * @return whether the component is a title header injected by this mechanism (marked with
     * the {@link #TITLE_HEADER_MARK} client property), so the stale-header removal and the row
     * mirroring never treat it as a host-placed label or row
     */
    static boolean isTitleHeader(Component component) {
        return component instanceof JComponent jComponent
                && Boolean.TRUE.equals(jComponent.getClientProperty(TITLE_HEADER_MARK));
    }

    /**
     * Repacks the popup's visible container after the title header was inserted at show time.
     * The JDK popup paths (lightweight, heavy, medium) pack the container before the contents
     * become showing, so the show-time header is added after the pack and the popup is one
     * header height too short. Resizing the lightweight content's parent container to its
     * preferred size fixes the lightweight and medium popups, which are containers inside the
     * invoker window; a heavyweight popup is a standalone {@code Window.Type.POPUP} whose own
     * size is set to its preferred size (guarded so an app frame is never touched).
     *
     * @param popupMenu the popup that was just titled
     */
    static void repackPopupAfterHeaderInsert(JPopupMenu popupMenu) {
        Container parent = popupMenu.getParent();
        if (parent != null) {
            parent.setSize(parent.getPreferredSize());
        }
        Window window = SwingUtilities.getWindowAncestor(popupMenu);
        if (window != null && window.getType() == Window.Type.POPUP) {
            window.setSize(window.getPreferredSize());
        }
    }

    /**
     * The show-time title hook of an action's popup menu. It runs on the popup's own
     * SHOWING_CHANGED hierarchy event, which the peer dispatches synchronously inside
     * {@code JPopupMenu.showPopup()} - that is, after every {@code willBecomeVisible} refill a
     * host may have attached and before the popup is painted. Hooking the hierarchy (not a
     * {@link javax.swing.event.PopupMenuListener}) is what makes the title order-independent:
     * a host that refills the popup in a listener (in either registration order) is always
     * superseded by the header that follows.
     */
    private static final class TitleHook implements HierarchyListener {
        final JIPipeDesktopToolBarAction action;
        final JPopupMenu popupMenu;

        TitleHook(JIPipeDesktopToolBarAction action, JPopupMenu popupMenu) {
            this.action = action;
            this.popupMenu = popupMenu;
        }

        @Override
        public void hierarchyChanged(HierarchyEvent event) {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0
                    && event.getSource() == popupMenu) {
                ensureTitleHeader(action, popupMenu);
            }
        }
    }

    /**
     * Creates a flat button that runs the given action. The button renders icon-only; the
     * label is carried as data. A null icon falls back to the inline label text.
     *
     * @param label   the label
     * @param tooltip the tooltip
     * @param icon    the icon
     * @param action  the action to run on click
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction button(String label, String tooltip, Icon icon, Runnable action) {
        JButton button = styleFlatButton(new JButton(), label, tooltip, icon, SwingConstants.LEFT);
        button.addActionListener(e -> action.run());
        return icon != null ? managedFixed(label, button, icon) : managed(label, button);
    }

    /**
     * Creates a flat button with a popup menu built from the given items. Null items become
     * separators. The button renders the icon plus a small caret (one composite icon); with a
     * null icon it falls back to the inline label text.
     *
     * @param label     the label
     * @param tooltip   the tooltip
     * @param icon      the icon
     * @param menuItems the menu items
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction menuButton(String label, String tooltip, Icon icon, Component... menuItems) {
        // The icon presentation is a 25-px-high natural-width button (icon plus caret); a null
        // icon falls back to the natural-width text presentation that normalizeHeight raises
        JButton button = icon != null
                ? styleMenuButton(new JButton(), label, tooltip, withCaret(icon), SwingConstants.LEFT)
                : styleFlatButton(new JButton(), label, tooltip, null, SwingConstants.LEFT);

        JPopupMenu menu = UIUtils.addPopupMenuToButton(button);
        for (Component item : menuItems) {
            if (item == null) {
                menu.addSeparator();
            } else {
                menu.add(item);
            }
        }
        JIPipeDesktopToolBarAction action = icon != null ? managedFixed(label, button, icon) : managed(label, button);
        action.setPopupMenu(menu);
        return action;
    }

    /**
     * Creates a flat toggle button. The button renders icon-only; the label is carried as
     * data. A null icon falls back to the inline label text.
     *
     * @param label    the label
     * @param tooltip  the tooltip
     * @param icon     the icon
     * @param selected the initial selection state
     * @param action   the action to run on toggle, receiving the button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction toggle(String label, String tooltip, Icon icon, boolean selected, Consumer<JToggleButton> action) {
        JToggleButton button = styleFlatButton(new JToggleButton(), label, tooltip, icon, SwingConstants.LEFT);
        button.setSelected(selected);
        button.addActionListener(e -> action.accept(button));
        return icon != null ? managedFixed(label, button, icon) : managed(label, button);
    }

    /**
     * Creates a flat check box. The check box keeps its natural text alignment and its inline
     * label (a bare check box is unreadable).
     *
     * @param label    the label
     * @param tooltip  the tooltip
     * @param selected the initial selection state
     * @param action   the action to run on change, receiving the check box
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction checkBox(String label, String tooltip, boolean selected, Consumer<JCheckBox> action) {
        JCheckBox check = new JCheckBox();
        styleFlatButton(check, label, tooltip, null, check.getHorizontalAlignment());
        check.setSelected(selected);
        check.addActionListener(e -> action.accept(check));
        return managed(label, check);
    }

    /**
     * Creates an icon-only flat toggle button styled by {@link UIUtils#makeButtonFlat25x25}.
     *
     * @param tooltip  the tooltip
     * @param icon     the icon
     * @param selected the initial selection state
     * @param action   the action to run on toggle, receiving the button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction iconToggle(String tooltip, Icon icon, boolean selected, Consumer<JToggleButton> action) {
        JToggleButton button = UIUtils.makeButtonFlat25x25(new JToggleButton());
        button.setToolTipText(tooltip);
        JIPipeDesktopAnchoredTooltip.install(button);
        button.setSelected(selected);
        button.setIcon(icon);
        button.addActionListener(e -> action.accept(button));
        return managedFixed(null, button, icon);
    }

    /**
     * Wraps a live combo box as a managed item. The combo keeps its own tooltip; the popup
     * rendering disassembles it into selectable rows.
     *
     * @param existing the live combo box
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction comboBox(JComboBox<?> existing) {
        return existingControl(existing);
    }

    /**
     * Wraps a live flat button as a managed item (for hosts that create the
     * button themselves, for example to customize its behavior). The button
     * keeps its own icon, tooltip and listeners.
     *
     * @param existing the live button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction button(JButton existing) {
        return existingControl(existing);
    }

    /**
     * Wraps a live single-line text field as a managed item (for example a
     * search field). The field keeps its own tooltip and preferred width; the
     * label for the popup surfaces is read from the tooltip.
     *
     * @param existing the live text field
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction textField(JTextField existing) {
        return existingControl(existing);
    }

    /**
     * Creates a flat indicator: a non-interactive status control (for example Row N/M) that
     * carries text and tooltip but no action. Consumers may attach their own popup to the
     * live button. Indicators are status controls, not actions: if a group containing one is
     * mirrored into a popup, the indicator renders as a clickable row that does nothing, so
     * do not add indicators to groups that can collapse or appear in the drawer.
     *
     * @param text    the text
     * @param tooltip the tooltip
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction indicator(String text, String tooltip) {
        JButton button = styleFlatButton(new JButton(), text, tooltip, null, SwingConstants.LEFT);
        return managed(text, button);
    }

    /**
     * Wraps a live status button (for example the zoom status button) as a managed indicator.
     * The button keeps its text, tooltip, and popup; the label is read from the control. Like
     * every indicator it is a status display, not an action, so do not add it to groups that
     * can collapse or appear in the drawer, where it would mirror as a clickable row that
     * does nothing.
     *
     * @param existing the live status button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction indicator(JButton existing) {
        return existingControl(existing);
    }

    /**
     * Wraps a live toggle button as a managed item. The label is read from the control.
     *
     * @param existing the live toggle button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction toggle(JToggleButton existing) {
        return existingControl(existing);
    }

    /**
     * Wraps a live check box as a managed item. The label is read from the control.
     *
     * @param existing the live check box
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction checkBox(JCheckBox existing) {
        return existingControl(existing);
    }

    /**
     * Wraps a live zoom control as a managed item. The control keeps its own tooltip and
     * popup menu; the label is read from the control (the tooltip, since the control itself
     * is a panel without text), so popup and drawer rows title from the tooltip. The popup
     * rendering mirrors the control as a submenu of the zoom menu's rows
     * ({@link JIPipeDesktopZoomControlUI#getZoomMenu()}).
     *
     * @param control the live zoom control
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction zoomControl(JIPipeDesktopZoomControlUI control) {
        JIPipeDesktopToolBarAction action = existingControl(control);
        // The zoom control's own dropdown (the status button's zoom menu) is a toolbar
        // dropdown popup like any button menu, so route it through the title seam: the action
        // labels it (read from the control's tooltip) and the show-time hook titles it. The
        // collapsed/drawer mirroring of the control is unaffected: it mirrors the zoom menu's
        // rows into its own submenu, which the mirroring skips the injected title header of.
        action.setPopupMenu(control.getZoomMenu());
        return action;
    }

    /**
     * Wraps one control with an inline label that names the control (for example FPS,
     * Mask color). The label stays visible inline: it names a control, not an action.
     *
     * @param label   the label of the control
     * @param control the control
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction labeledControl(String label, JComponent control) {
        JIPipeDesktopAnchoredTooltip.install(control);
        return managed(label, UIUtils.boxHorizontal(new JLabel(label), control));
    }

    /**
     * Applies the standard flat small-button presentation to a button: non-opaque, tooltip,
     * icon, and text alignment. Icon-only rendering: the label is not set as text when an icon
     * exists (the action wrapper carries it as data); a null icon falls back to the inline
     * label text. Icon-bearing buttons are fixed 25x25 (the app's flat button convention,
     * {@link UIUtils#makeButtonFlatWithSize}); buttons without an icon (the text fallback and
     * check boxes) keep their natural width with a 3 px border, and
     * {@link #normalizeHeight(JComponent)} raises their height to the standard in
     * {@link #managed(String, JComponent, Icon)}.
     * <p>
     * Icon-bearing buttons center their content (the passed alignment still applies to
     * text-bearing buttons, where it is visually irrelevant at natural width): centered icons
     * in the fixed 25x25 box so the rounded selected/pressed highlight reads centered around
     * the icon (round-5 ruling 3; the highlight painter was already symmetric).
     *
     * @param button              the button
     * @param label               the label
     * @param tooltip             the tooltip
     * @param icon                the icon
     * @param horizontalAlignment the text alignment; pass the button's current alignment to
     *                            keep its natural alignment. Ignored when an icon is set,
     *                            which centers the content instead
     * @return the styled button
     */
    private static <T extends AbstractButton> T styleFlatButton(T button, String label, String tooltip, Icon icon, int horizontalAlignment) {
        button.setOpaque(false);
        button.setToolTipText(tooltip);
        JIPipeDesktopAnchoredTooltip.install(button);
        button.setText(icon != null ? null : label);
        button.setIcon(icon);
        button.setHorizontalAlignment(icon != null ? SwingConstants.CENTER : horizontalAlignment);
        if (icon != null) {
            UIUtils.makeButtonFlatWithSize(button, 25, 3);
        } else {
            button.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));
        }
        return button;
    }

    /**
     * Applies the unified menu-button presentation: the icon plus caret composite (or the
     * inline label text with the caret for a null icon), a 3 px border, and a fixed 25 px
     * height at the natural width. The icon plus caret composite is wider than 25, so the
     * width is left natural (only the height is pinned); the fixed 25 px row height keeps the
     * menu buttons aligned with the 25x25 icon buttons of the row.
     *
     * @param button              the button
     * @param label               the label (not shown as text when an icon exists)
     * @param tooltip             the tooltip
     * @param icon                the icon plus caret composite, or null for the text fallback
     * @param horizontalAlignment the text alignment
     * @return the styled button
     */
    private static <T extends AbstractButton> T styleMenuButton(T button, String label, String tooltip, Icon icon, int horizontalAlignment) {
        button.setOpaque(false);
        button.setToolTipText(tooltip);
        JIPipeDesktopAnchoredTooltip.install(button);
        button.setText(icon != null ? null : label);
        button.setIcon(icon);
        button.setHorizontalAlignment(horizontalAlignment);
        button.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));
        button.setPreferredSize(new Dimension(button.getPreferredSize().width, 25));
        return button;
    }

    /**
     * Finishes a managed action created by a factory: stores the label as data and normalizes
     * the control to the standard height.
     *
     * @param label    the label
     * @param control  the created control
     * @return the action item
     */
    private static JIPipeDesktopToolBarAction managed(String label, JComponent control) {
        return managed(label, control, null);
    }

    /**
     * Finishes a managed action created by a factory: stores the label and the base icon as
     * data and normalizes the control to the standard height.
     *
     * @param label    the label
     * @param control  the created control
     * @param baseIcon the base icon carried as data, or null for controls without an icon
     * @return the action item
     */
    private static JIPipeDesktopToolBarAction managed(String label, JComponent control, Icon baseIcon) {
        JIPipeDesktopToolBarAction action = new JIPipeDesktopToolBarAction(control);
        action.label = label;
        action.baseIcon = baseIcon;
        // The label doubles as the control's accessible name: wrapping an already managed
        // control again (a factory product handed into its existing-control factory) reads
        // the short name back instead of falling to the tooltip sentence
        control.getAccessibleContext().setAccessibleName(label);
        normalizeHeight(control);
        return action;
    }

    /**
     * Finishes a managed action whose control is already fixed to the app's flat-button
     * convention (the icon-bearing buttons and icon toggle at 25x25, the menu buttons at a
     * fixed 25 px height with their natural width): stores the label and base icon as data but
     * does not raise the control to the standard height, which is only for the natural-height
     * controls (the row height is the standard plus padding, and the fixed buttons are centered
     * within it).
     *
     * @param label    the label
     * @param control  the created control, already sized to the flat-button convention
     * @param baseIcon the base icon carried as data, or null for controls without an icon
     * @return the action item
     */
    private static JIPipeDesktopToolBarAction managedFixed(String label, JComponent control, Icon baseIcon) {
        JIPipeDesktopToolBarAction action = new JIPipeDesktopToolBarAction(control);
        action.label = label;
        action.baseIcon = baseIcon;
        control.getAccessibleContext().setAccessibleName(label);
        return action;
    }

    /**
     * Wraps a live control as a managed action: the label is read from the control and the
     * control is normalized to the standard height. The control keeps its own tooltip.
     * <p>
     * Icon-only buttons (an {@link AbstractButton} whose text is null or blank and whose
     * icon is non-null) are instead fixed to the app's flat-button convention,
     * {@link UIUtils#makeButtonFlatWithSize} at 25x25 with a 3 px border, exactly like the
     * factory-created fixed buttons: they join the 25x25 convention so their selected and
     * pressed highlights (painted as rounded rects of the button's size) match the
     * 25x25 neighbors, and {@link #normalizeHeight(JComponent)} is skipped because they
     * are already at the convention. Every other control keeps the normalized height only.
     * The 25x25 box is set on the control, not on the wrapper: the expanded wrappers
     * (the group wrapper panels filled by the toolbar's {@code fillExpandedWrapper}) are
     * borderless preferred-size panels that add the item components as-is, with no decoration
     * around them, so the control itself defines its 25x25 footprint in the row.
     *
     * @param control the live control
     * @return the action item
     */
    private static JIPipeDesktopToolBarAction existingControl(JComponent control) {
        JIPipeDesktopToolBarAction action = new JIPipeDesktopToolBarAction(control);
        action.label = controlLabel(control);
        control.getAccessibleContext().setAccessibleName(action.label);
        AbstractButton iconOnlyButton = asIconOnlyButton(control);
        if (iconOnlyButton != null) {
            UIUtils.makeButtonFlatWithSize(iconOnlyButton, 25, 3);
        } else {
            normalizeHeight(control);
        }
        JIPipeDesktopAnchoredTooltip.install(control);
        return action;
    }

    /**
     * @param control the control to check
     * @return the control as an icon-only button (an {@link AbstractButton} whose text is
     * null or blank and whose icon is non-null: the shape that joins the 25x25
     * flat-button convention in {@link #existingControl(JComponent)}), or null for every
     * other control
     */
    private static AbstractButton asIconOnlyButton(JComponent control) {
        if (control instanceof AbstractButton button
                && (button.getText() == null || button.getText().isBlank())
                && button.getIcon() != null) {
            return button;
        }
        return null;
    }

    /**
     * @return the label of a live control: its text, then its accessible name when non-blank
     * (factory products carry their label there, so a re-wrapped icon-only control gets its
     * short name back instead of its tooltip sentence), then its tooltip. Package-private:
     * also titles the mirrored row of a non-button control (the zoom control submenu).
     */
    static String controlLabel(JComponent control) {
        if (control instanceof AbstractButton button) {
            String text = button.getText();
            if (text != null && !text.isBlank()) {
                return text;
            }
        }
        String accessibleName = control.getAccessibleContext().getAccessibleName();
        if (accessibleName != null && !accessibleName.isBlank()) {
            return accessibleName;
        }
        return control.getToolTipText();
    }

    /**
     * Composes the menu button icon: the source icon with the dropdown caret icon
     * ({@code actions/menu-drop-down.png}) painted to its right (the 2 px gap is a pure gap).
     * The composite is sized from the two icons only: its height is the maximum of both icon
     * heights, and each icon is centered vertically. A null source icon yields null (the
     * action falls back to its inline label text); a missing caret resource leaves the source
     * icon unchanged. Package-private so the group's collapsed menu button reuses the same
     * composite.
     *
     * @param icon the source icon
     * @return the composite icon, or null when there is no source icon
     */
    static Icon withCaret(Icon icon) {
        if (icon == null) {
            return null;
        }
        Icon caret = JIPipe.RESOURCES.getIcon16("actions/menu-drop-down.png");
        if (caret == null || caret.getIconWidth() <= 0) {
            return icon;
        }
        int gap = 2;
        int height = Math.max(icon.getIconHeight(), caret.getIconHeight());
        int iconOffsetY = (height - icon.getIconHeight()) / 2;
        int caretX = icon.getIconWidth() + gap;
        int caretOffsetY = (height - caret.getIconHeight()) / 2;
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                icon.paintIcon(c, g, x, y + iconOffsetY);
                caret.paintIcon(c, g, x + caretX, y + caretOffsetY);
            }

            @Override
            public int getIconWidth() {
                return icon.getIconWidth() + gap + caret.getIconWidth();
            }

            @Override
            public int getIconHeight() {
                return height;
            }
        };
    }

    /**
     * Raises the preferred height of controls shorter than the standard control height to it
     * (the width is untouched). The row height is the standard plus the row's vertical
     * padding, and controls taller than the standard are not expected because every managed
     * type is in the reference set.
     *
     * @param control the control to normalize
     */
    /**
     * Raises a control's preferred height to the standard height: the control keeps its live
     * preferred width and gains the missing height as inner vertical border padding (which
     * centers the content without moving the control's outline). The width must stay live: a
     * pinned preferred size freezes the width measured at construction time, so a later label
     * change rendered clipped (the level toggles' record counts clipped to "warni...", owner
     * report 2026-12-03: Swing's compound label layout truncates a text that does not fit the
     * view rect with an ellipsis).
     */
    static void normalizeHeight(JComponent control) {
        int standard = standardControlHeight();
        Dimension preferred = control.getPreferredSize();
        if (preferred.height >= standard) {
            return;
        }
        int extra = standard - preferred.height;
        int top = extra / 2;
        int bottom = extra - top;
        control.setBorder(new CompoundBorder(control.getBorder(),
                BorderFactory.createEmptyBorder(top, 0, bottom, 0)));
    }

    /**
     * @return the standard control height: the maximum preferred height over the reference
     * set (flat icon button, text-bearing collapsed-menu button, combo box, spinner, check
     * box), measured once against the current font and look and feel
     */
    static int standardControlHeight() {
        return StandardHeightHolder.VALUE;
    }

    private static int measureStandardControlHeight() {
        List<JComponent> referenceSet = new ArrayList<>();

        // The flat icon button of the row (the app's fixed 25x25 flat button convention)
        referenceSet.add(UIUtils.makeButtonFlatWithSize(new JButton(), 25, 3));

        // A text-bearing collapsed-menu button (same presentation as the group's button:
        // natural width, 3 px border, dropdown caret)
        JButton collapsedMenuButton = new JButton();
        collapsedMenuButton.setOpaque(false);
        collapsedMenuButton.setText("Menu");
        Icon caret = JIPipe.RESOURCES.getIcon16("actions/menu-drop-down.png");
        if (caret != null && caret.getIconWidth() > 0) {
            collapsedMenuButton.setIcon(caret);
            collapsedMenuButton.setHorizontalTextPosition(SwingConstants.LEFT);
        }
        collapsedMenuButton.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));
        referenceSet.add(collapsedMenuButton);

        referenceSet.add(new JComboBox<String>());
        referenceSet.add(new JSpinner());
        referenceSet.add(new JCheckBox("Check"));

        int height = 0;
        for (JComponent component : referenceSet) {
            height = Math.max(height, component.getPreferredSize().height);
        }
        return height;
    }

    /**
     * Lazily measures the standard control height once per JVM (thread-safe by class
     * initialization).
     * <p>
     * Shared once-per-JVM probe contract (work item #1428, item 4): the value is measured
     * once per JVM under the look and feel live at first use; a later look and feel or theme
     * switch does NOT re-measure it. A runtime switch that changes font metrics leaves a
     * bounded row-height skew, caught by the by-eye pass. This is the accepted shared
     * precedent of the two probes ({@link #standardControlHeight()} and
     * {@link JIPipeDesktopToolBar#islandZoomControlHeight()}), kept as once-per-JVM
     * statics with no invalidation machinery.
     */
    private static final class StandardHeightHolder {
        private static final int VALUE = measureStandardControlHeight();
    }
}
