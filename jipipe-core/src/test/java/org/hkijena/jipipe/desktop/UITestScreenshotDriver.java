package org.hkijena.jipipe.desktop;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.parameters.JIPipeManualParameterAccess;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection.ParameterChangedEventEmitter;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection.ParameterStructureChangedEventEmitter;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection.ParameterUIChangedEventEmitter;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopDummyWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.api.dataviewer.JIPipeDesktopDataViewer;
import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopDataTableToolBarGroups;
import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopExtendedDataTableUI;
import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopExtendedMultiDataTableUI;
import org.hkijena.jipipe.desktop.app.tableeditor.JIPipeDesktopTableEditor;
import org.hkijena.jipipe.desktop.commons.components.project.JIPipeDesktopDataPreviewControlUI;
import org.hkijena.jipipe.desktop.commons.components.search.JIPipeDesktopSearchTextField;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarDesign;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver;
import org.hkijena.jipipe.desktop.commons.components.tabs.JIPipeDesktopTabPane;
import org.hkijena.jipipe.desktop.commons.theme.JIPipeDesktopUITheme;
import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;
import org.hkijena.jipipe.plugins.cef.JIPipeCefClientService;
import org.hkijena.jipipe.plugins.parameters.library.table.ParameterTable;
import org.hkijena.jipipe.plugins.parameters.library.table.ParameterTableEditorWindow;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGeneralDataApplicationSettings;
import org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.utils.data.OwningStore;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;
import ij.ImagePlus;
import ij.process.ByteProcessor;
import net.imagej.patcher.LegacyInjector;
import org.scijava.Context;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Dev tool that renders real UIs and captures them as PNGs. Not a test: a screenshot driver so
 * agents can look at the UIs they change. Run via:
 * <pre>
 * xvfb-run -a -s "-screen 0 1600x1200x24" java --add-opens=java.base/java.lang=ALL-UNNAMED -cp \
 *     jipipe-core/target/classes:jipipe-core/target/test-classes:$(cat cp.txt) \
 *     org.hkijena.jipipe.desktop.UITestScreenshotDriver &lt;mode&gt; &lt;output-dir&gt;
 * </pre>
 * The add-opens flag is required: the data-table-ui mode boots the JIPipe runtime, whose
 * ImageJ1 legacy patcher needs it (the Maven test run passes the same flag via the surefire
 * argLine).
 * Modes are extensible: each mode writes its PNGs into the output directory and returns. The
 * capture renders the real component tree (theme, layout, and open popups included) into an
 * image via {@code printAll}: reading the X root window back is unreliable under Xvfb, and the
 * component-tree render shows exactly what a user would see. Popups that do not fit the frame
 * are realized as separate windows; the capture composites those windows back over the frame
 * at their screen positions.
 */
public final class UITestScreenshotDriver {

    static {
        // Arms the ImageJ1 legacy patcher before anything loads ij.* classes: the data
        // table UI mode boots the JIPipe runtime, and this driver has no launcher session
        // (the test suite arms the same patcher via its LauncherSessionListener)
        LegacyInjector.preinit();
    }

    private UITestScreenshotDriver() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: UITestScreenshotDriver <mode> <output-dir>");
            System.exit(2);
            return;
        }
        String mode = args[0];
        Path outputDir = Path.of(args[1]);
        Files.createDirectories(outputDir);

        int exitCode = 0;
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    installTheme();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            switch (mode) {
                case "toolbar" -> runToolbarMode(outputDir);
                case "data-table-ui" -> runDataTableUIMode(outputDir);
                case "table-editor" -> runTableEditorMode(outputDir);
                case "core-consumers" -> runCoreConsumersMode(outputDir);
                case "dock-toolbar" -> runDockToolBarMode(outputDir);
                case "image-viewer" -> runImageViewerMode(outputDir);
                case "panel-toolbars" -> runPanelToolBarsMode(outputDir);
                case "island" -> runIslandMode(outputDir);
                default -> {
                    System.err.println("Unknown mode: " + mode);
                    exitCode = 2;
                }
            }
        } catch (Throwable t) {
            t.printStackTrace();
            exitCode = 1;
        } finally {
            System.exit(exitCode);
        }
    }

    /**
     * Installs the default JIPipe Light look (the same modern Metal theme the desktop app
     * starts with) so the screenshots show the real theme. Plain Metal is set first: the
     * JIPipe theme scans every UIDefaults key, which forces lazily-created border values, and
     * those need an already-initialized look-and-feel defaults table (on a fresh JVM the
     * first-time table is null while it is being built, so the scan would fail).
     */
    private static void installTheme() throws Exception {
        UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        ThemeUtils.switchTheme(JIPipeDesktopUITheme.Modern, ThemeUtils.getStyleFromId(ThemeUtils.DEFAULT_STYLE_ID));
    }

    // ==================================================================
    // Mode: toolbar (the adaptive toolbar, assembled like the cache browser's)
    // ==================================================================

    /**
     * Renders the adaptive toolbar with the cache browser's group composition plus the
     * non-degrading anchor group of the embedded data table UI, and captures: the wide row,
     * the narrow row (groups collapsed and drawn), a collapsed-menu popup with the
     * disassembled combo submenu, and the chevron's drawer with the disassembled combo
     * submenu.
     */
    private static void runToolbarMode(Path outputDir) throws Exception {
        JFrame[] frameHolder = new JFrame[1];
        JIPipeDesktopToolBar[] toolBarHolder = new JIPipeDesktopToolBar[1];

        SwingUtilities.invokeAndWait(() -> {
            JIPipeDesktopToolBar toolBar = buildCacheBrowserLikeToolBar();
            JFrame frame = new JFrame("Toolbar screenshot driver");
            // Undecorated: the X11 peer would paint its title bar over the top of the content
            // (the frame reports no insets there), which corrupts the printAll capture
            frame.setUndecorated(true);
            frame.setLayout(new BorderLayout());
            frame.add(toolBar, BorderLayout.NORTH);
            JLabel filler = new JLabel("Data table preview", SwingConstants.CENTER);
            frame.add(filler, BorderLayout.CENTER);
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setSize(1200, 400);
            frame.setLocation(50, 50);
            frame.setVisible(true);
            frameHolder[0] = frame;
            toolBarHolder[0] = toolBar;
        });
        applySizeAndSettle(frameHolder[0], 1200, 400);
        capture(frameHolder[0], outputDir.resolve("toolbar-wide.png"));

        applySizeAndSettle(frameHolder[0], 520, 400);
        capture(frameHolder[0], outputDir.resolve("toolbar-narrow.png"));

        // The collapsed-menu shot needs the Cache group collapsed: shrink until its
        // collapsed-menu button is on the row (the icon-only row widths collapse the group
        // below 320, so the sweep must reach 200)
        int width = 520;
        while (width > 200) {
            if (hasCollapsedCacheButton(toolBarHolder[0])) {
                break;
            }
            width -= 20;
            applySizeAndSettle(frameHolder[0], width, 400);
        }
        System.out.println("Collapsed-menu shot at width " + width);
        openCollapsedMenuPopup(frameHolder[0], toolBarHolder[0]);
        capture(frameHolder[0], outputDir.resolve("popup-collapsed-menu.png"));

        // The drawer shot needs the Cache group drawn into the drawer (no combo left on the
        // row); the frame grows tall so the whole drawer content is visible
        closeAllPopups(frameHolder[0]);
        while (width > 200) {
            if (isCacheInDrawer(toolBarHolder[0])) {
                break;
            }
            width -= 20;
            applySizeAndSettle(frameHolder[0], width, 800);
        }
        System.out.println("Drawer shot at width " + width);
        openDrawerPopup(frameHolder[0], toolBarHolder[0]);
        capture(frameHolder[0], outputDir.resolve("popup-drawer.png"));

        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());
    }

    /**
     * Assembles the toolbar like the cache browser's: the Cache group (slot combo, AI chat
     * attachment, Update cache menu), the Import/Export group, the Manage group, the Table
     * group, and the anchor group of the embedded data table UI (which never degrades).
     */
    private static JIPipeDesktopToolBar buildCacheBrowserLikeToolBar() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);

        JIPipeDesktopToolBar.Group data = toolBar.getOrCreateGroup("data", "Data", JIPipeDesktopToolBarSolver.Tier.ANCHOR);
        data.addAction(JIPipeDesktopToolBarAction.button("First row", "Goes to the first row",
                JIPipe.RESOURCES.getIcon16("actions/go-first.png"), () -> {
                }));
        data.addAction(JIPipeDesktopToolBarAction.button("Previous row", "Goes to the previous row",
                JIPipe.RESOURCES.getIcon16("actions/go-previous.png"), () -> {
                }));
        data.addAction(JIPipeDesktopToolBarAction.button("Next row", "Goes to the next row",
                JIPipe.RESOURCES.getIcon16("actions/go-next.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group cache = toolBar.getOrCreateGroup("cache", "Cache", JIPipeDesktopToolBarSolver.Tier.PRIMARY);
        JComboBox<String> slotSelection = new JComboBox<>();
        DefaultComboBoxModel<String> model = new DefaultComboBoxModel<>();
        model.addElement(null);
        model.addElement("Output: Image");
        model.addElement("Output: Table");
        model.addElement("Output: ROI list");
        slotSelection.setModel(model);
        slotSelection.setSelectedItem("Output: Table");
        // A renderer like the cache browser's: the popup rows must mirror what the expanded
        // combo shows (renderer text and icon), not the elements' toString()
        Icon slotIcon = JIPipe.RESOURCES.getIcon16("actions/table.png");
        slotSelection.setRenderer((list, value, index, isSelected, cellHasFocus) -> {
            JLabel label = new JLabel(value == null ? "All outputs" : value + " slot");
            label.setIcon(value == null ? null : slotIcon);
            return label;
        });
        cache.addAction(JIPipeDesktopToolBarAction.comboBox(slotSelection));
        cache.addAction(JIPipeDesktopToolBarAction.button("Attach to AI chat",
                "Attaches a summary of the displayed result(s) to the AI chat",
                JIPipe.RESOURCES.getIcon16("actions/mail-attachment.png"), () -> {
                }));
        cache.addAction(JIPipeDesktopToolBarAction.menuButton("Update cache",
                "Updates the cache. Intermediate results are not stored",
                JIPipe.RESOURCES.getIcon16("actions/update-cache.png"),
                new JMenuItem("Update cache"),
                new JMenuItem("Cache intermediate results")));

        JIPipeDesktopToolBar.Group export = toolBar.getOrCreateGroup("export", "Export", JIPipeDesktopToolBarSolver.Tier.SECONDARY);
        export.setLabel("Import/Export");
        export.setMenuOnly(true);
        export.addAction(JIPipeDesktopToolBarAction.button("Import cache", "Imports the whole cache from a directory",
                JIPipe.RESOURCES.getIcon16("actions/document-import.png"), () -> {
                }));
        export.addAction(JIPipeDesktopToolBarAction.button("Export cache", "Exports the whole cache into a directory",
                JIPipe.RESOURCES.getIcon16("actions/document-export.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group cacheManage = toolBar.getOrCreateGroup("cache-manage", "Manage", JIPipeDesktopToolBarSolver.Tier.TERTIARY);
        cacheManage.addAction(JIPipeDesktopToolBarAction.button("Clear all", "Clears all cached data of this node",
                JIPipe.RESOURCES.getIcon16("actions/clear-brush.png"), () -> {
                }));
        cacheManage.addAction(JIPipeDesktopToolBarAction.button("Clear outdated",
                "Clears all cached data of this node that was not generated with the current parameters",
                JIPipe.RESOURCES.getIcon16("actions/document-open-recent.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group table = toolBar.getOrCreateGroup("table", "Table", JIPipeDesktopToolBarSolver.Tier.TERTIARY, 1);
        table.addAction(JIPipeDesktopToolBarAction.button("Add row", "Adds a row",
                JIPipe.RESOURCES.getIcon16("actions/insert-table-row.png"), () -> {
                }));
        table.addAction(JIPipeDesktopToolBarAction.button("Remove row", "Removes the selected row",
                JIPipe.RESOURCES.getIcon16("actions/delete-table-row.png"), () -> {
                }));
        table.addAction(JIPipeDesktopToolBarAction.button("Add column", "Adds a column",
                JIPipe.RESOURCES.getIcon16("actions/insert-table.png"), () -> {
                }));

        toolBar.rebuild();
        return toolBar;
    }

    private static boolean hasCollapsedCacheButton(JIPipeDesktopToolBar toolBar) {
        boolean[] found = new boolean[1];
        try {
            SwingUtilities.invokeAndWait(() -> found[0] = findButtonByTooltip(toolBar, "Cache") != null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return found[0];
    }

    private static boolean isCacheInDrawer(JIPipeDesktopToolBar toolBar) {
        boolean[] inDrawer = new boolean[1];
        try {
            SwingUtilities.invokeAndWait(() -> inDrawer[0] =
                    findButtonByTooltip(toolBar, "Cache") == null && !containsComboBox(toolBar));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return inDrawer[0];
    }

    /**
     * Shows the collapsed-menu popup of the Cache group by dispatching a real mouse click on
     * its collapsed-menu button, then opens the disassembled combo submenu inside it.
     */
    private static void openCollapsedMenuPopup(JFrame frame, JIPipeDesktopToolBar toolBar) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JButton button = findButtonByTooltip(toolBar, "Cache");
            if (button == null) {
                throw new IllegalStateException("The Cache group is not collapsed");
            }
            button.dispatchEvent(new MouseEvent(button, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0,
                    button.getWidth() / 2, button.getHeight() / 2, 1, false, MouseEvent.BUTTON1));
        });
        settle();
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu popup = findVisiblePopupWithInvokerTooltip(frame, "Cache");
            if (popup == null) {
                throw new IllegalStateException("The collapsed-menu popup did not open");
            }
            JMenu comboSubmenu = findComboSubmenu(popup);
            if (comboSubmenu != null) {
                comboSubmenu.setPopupMenuVisible(true);
            }
        });
        settle();
    }

    /**
     * Shows the chevron's drawer popup by dispatching a real mouse click, then opens the
     * disassembled combo submenu inside the drawer.
     */
    private static void openDrawerPopup(JFrame frame, JIPipeDesktopToolBar toolBar) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JButton chevron = findChevron(toolBar);
            if (chevron == null) {
                throw new IllegalStateException("The chevron is not on the row (no group in the drawer)");
            }
            chevron.dispatchEvent(new MouseEvent(chevron, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0,
                    chevron.getWidth() / 2, chevron.getHeight() / 2, 1, false, MouseEvent.BUTTON1));
        });
        settle();
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu drawer = findVisiblePopup(frame);
            if (drawer == null) {
                throw new IllegalStateException("The drawer popup did not open");
            }
            JMenu comboSubmenu = findComboSubmenu(drawer);
            if (comboSubmenu != null) {
                comboSubmenu.setPopupMenuVisible(true);
            }
        });
        settle();
    }

    private static void applySizeAndSettle(JFrame frame, int width, int height) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            frame.setSize(width, height);
            // A synchronous full re-layout: relayout() revalidates asynchronously, and the
            // plain validate() path skips valid children (the root pane chain stays valid
            // after a relayout filled the row), so stale bounds survive. Invalidating every
            // container forces validate() to descend through the whole tree.
            invalidateTree(frame);
            frame.validate();
        });
        settle();
    }

    /**
     * Lets the EDT finish pending work (layout, popup realization, and paints) before the next
     * step or capture: two EDT sync points, then a robot idle wait and a short fixed delay, so
     * a capture always reflects settled paints.
     */
    private static void settle() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
        });
        SwingUtilities.invokeAndWait(() -> {
        });
        if (robot == null) {
            robot = new Robot();
        }
        robot.waitForIdle();
        Thread.sleep(200);
    }

    /**
     * The robot of the driver (created lazily; headful only).
     */
    private static Robot robot;

    /**
     * Renders the frame (theme, layout, and open popups included) into a PNG. Runs on the EDT.
     * Popups realized in their own windows (they do not fit the frame) are composited over the
     * frame render at their screen positions.
     */
    private static void capture(JFrame frame, Path path) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                // Fresh bounds for the whole tree before painting
                invalidateTree(frame);
                frame.validate();

                // The frame render
                BufferedImage frameImage = new BufferedImage(frame.getWidth(), frame.getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = frameImage.createGraphics();
                frame.printAll(graphics);
                graphics.dispose();

                // Realized popup windows, rendered and composited over the frame
                Point frameLocation = frame.getLocationOnScreen();
                List<BufferedImage> popupImages = new ArrayList<>();
                List<Point> popupOffsets = new ArrayList<>();
                for (Window window : Window.getWindows()) {
                    if (window == frame || !window.isShowing() || !containsVisiblePopup(window)) {
                        continue;
                    }
                    BufferedImage popupImage = new BufferedImage(window.getWidth(), window.getHeight(), BufferedImage.TYPE_INT_RGB);
                    Graphics2D popupGraphics = popupImage.createGraphics();
                    window.printAll(popupGraphics);
                    popupGraphics.dispose();
                    popupImages.add(popupImage);
                    Point location = window.getLocationOnScreen();
                    popupOffsets.add(new Point(location.x - frameLocation.x, location.y - frameLocation.y));
                }

                // The image spans the frame plus every popup window
                int minX = 0;
                int minY = 0;
                int maxX = frameImage.getWidth();
                int maxY = frameImage.getHeight();
                for (int i = 0; i < popupOffsets.size(); i++) {
                    Point offset = popupOffsets.get(i);
                    BufferedImage popupImage = popupImages.get(i);
                    minX = Math.min(minX, offset.x);
                    minY = Math.min(minY, offset.y);
                    maxX = Math.max(maxX, offset.x + popupImage.getWidth());
                    maxY = Math.max(maxY, offset.y + popupImage.getHeight());
                }
                BufferedImage image = new BufferedImage(maxX - minX, maxY - minY, BufferedImage.TYPE_INT_RGB);
                Graphics2D combined = image.createGraphics();
                // Neutral backdrop for the area outside the frame (popup windows extend past it)
                combined.setColor(new Color(0xEEEEEE));
                combined.fillRect(0, 0, image.getWidth(), image.getHeight());
                combined.drawImage(frameImage, -minX, -minY, null);
                for (int i = 0; i < popupImages.size(); i++) {
                    combined.drawImage(popupImages.get(i), popupOffsets.get(i).x - minX, popupOffsets.get(i).y - minY, null);
                }
                combined.dispose();

                ImageIO.write(image, "png", path.toFile());
                System.out.println("Captured " + path);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * Invalidates every container of the tree (like the package-private invalidateTree).
     */
    private static void invalidateTree(Component component) {
        component.invalidate();
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                invalidateTree(child);
            }
        }
    }

    // ==================================================================
    // Mode: data-table-ui (the extended data table UIs, work item #1400)
    // ==================================================================

    /**
     * Renders the real {@link JIPipeDesktopExtendedDataTableUI} and the real
     * {@link JIPipeDesktopExtendedMultiDataTableUI}, each with an empty data table, and
     * captures a wide and a narrow window of both: the adaptive toolbar row (the slimmed
     * Table group plus the Export menu), the search row, the table header, and the bottom
     * toolbar with the info label and the preview state controls. The UIs are constructed
     * against a stub workbench: their constructors need a workbench reference and a
     * {@code Store<JIPipeDataTable>}, but the layout does not need a live project workbench.
     * The info labels get a representative text in the exact format the UIs produce
     * (rows plus selection count) to stress the narrow width.
     */
    private static void runDataTableUIMode(Path outputDir) throws Exception {
        // The UIs read the application settings singleton (the preview size zoom control and
        // the toggle state), which requires the JIPipe runtime
        JIPipe.ensureInstance();
        JFrame[] frameHolder = new JFrame[1];

        SwingUtilities.invokeAndWait(() -> {
            JIPipeDesktopExtendedDataTableUI ui = new JIPipeDesktopExtendedDataTableUI(
                    new StubDesktopWorkbench(), new OwningStore<>(new JIPipeDataTable(JIPipeData.class)), false, false);
            setRepresentativeInfoText(ui, "1234 rows, 12 selected");
            JFrame frame = new JFrame("Data table UI screenshot driver");
            // Undecorated: the X11 peer would paint its title bar over the top of the content
            // (the frame reports no insets there), which corrupts the printAll capture
            frame.setUndecorated(true);
            frame.setLayout(new BorderLayout());
            frame.add(ui, BorderLayout.CENTER);
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setLocation(50, 50);
            frame.setVisible(true);
            frameHolder[0] = frame;
        });
        applySizeAndSettle(frameHolder[0], 1200, 400);
        capture(frameHolder[0], outputDir.resolve("data-table-wide.png"));
        applySizeAndSettle(frameHolder[0], 520, 400);
        capture(frameHolder[0], outputDir.resolve("data-table-narrow.png"));
        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());

        SwingUtilities.invokeAndWait(() -> {
            JIPipeDesktopExtendedMultiDataTableUI ui = new JIPipeDesktopExtendedMultiDataTableUI(
                    new StubDesktopWorkbench(), List.of(new OwningStore<>(new JIPipeDataTable(JIPipeData.class))), false);
            setRepresentativeInfoText(ui, "1234 rows across 3 tables, 12 selected");
            JFrame frame = new JFrame("Data table UI screenshot driver");
            frame.setUndecorated(true);
            frame.setLayout(new BorderLayout());
            frame.add(ui, BorderLayout.CENTER);
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setLocation(50, 50);
            frame.setVisible(true);
            frameHolder[0] = frame;
        });
        applySizeAndSettle(frameHolder[0], 1200, 400);
        capture(frameHolder[0], outputDir.resolve("data-table-multi-wide.png"));
        applySizeAndSettle(frameHolder[0], 520, 400);
        capture(frameHolder[0], outputDir.resolve("data-table-multi-narrow.png"));
        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());
    }

    // ==================================================================
    // Mode: table-editor (the spreadsheet editor of the ResultsTableData family, work item #1400)
    // ==================================================================

    /**
     * Renders the real {@link JIPipeDesktopTableEditor} with a small dummy
     * {@link ResultsTableData} (four rows, a string and a numeric column), hosted exactly like
     * the editor's standalone window: the editor's own toolbar at NORTH and the editor at
     * CENTER. Captures a wide window (the row ordered by tier; lower-tier groups degrade into
     * the collapsed menus and the drawer per the solver) and a narrow one (the degraded row).
     * The editor constructor does not need the JIPipe runtime
     * (it falls back to a detached settings instance), so unlike the data-table-ui mode this
     * mode boots no runtime.
     */
    private static void runTableEditorMode(Path outputDir) throws Exception {
        JFrame[] frameHolder = new JFrame[1];

        SwingUtilities.invokeAndWait(() -> {
            ResultsTableData tableData = new ResultsTableData();
            tableData.addRows(4);
            tableData.addColumn("Label", true);
            tableData.addColumn("Value", false);
            for (int row = 0; row < 4; row++) {
                tableData.setValueAt("Row " + (row + 1), row, "Label");
                tableData.setValueAt(row * 10.0, row, "Value");
            }
            JIPipeDesktopTableEditor editor = new JIPipeDesktopTableEditor(new StubDesktopWorkbench(), tableData);
            JFrame frame = new JFrame("Table editor screenshot driver");
            // Undecorated: the X11 peer would paint its title bar over the top of the content
            // (the frame reports no insets there), which corrupts the printAll capture
            frame.setUndecorated(true);
            frame.setLayout(new BorderLayout());
            frame.add(editor.getToolBar(), BorderLayout.NORTH);
            frame.add(editor, BorderLayout.CENTER);
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setLocation(50, 50);
            frame.setVisible(true);
            frameHolder[0] = frame;
        });
        applySizeAndSettle(frameHolder[0], 1200, 500);
        capture(frameHolder[0], outputDir.resolve("table-editor-wide.png"));
        applySizeAndSettle(frameHolder[0], 560, 500);
        capture(frameHolder[0], outputDir.resolve("table-editor-narrow.png"));
        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());
    }

    // ==================================================================
    // Mode: core-consumers (parameter table editor + result slot table toolbar, work item #1400)
    // ==================================================================

    /**
     * Renders the real {@link org.hkijena.jipipe.plugins.parameters.library.table.ParameterTableEditorWindow}
     * with a small sample table (two columns, three rows): the window is constructible with the
     * stub workbench because it only stores the reference during construction; the parameter
     * columns need the runtime's parameter type registry, so unlike the table-editor mode this
     * mode boots the runtime. Captures the window content pane (the toolbar row over the table
     * and the sidebar) wide and narrow: the window frame is decorated, and under Xvfb the peer
     * would paint its title bar over the printAll render, so the content pane is rendered
     * instead of the frame.
     * <p>
     * The real {@link org.hkijena.jipipe.desktop.app.resultanalysis.JIPipeDesktopResultDataSlotTableUI}
     * cannot be constructed with light context: it needs a concrete {@code JIPipeDataSlot}
     * (abstract; node plus slot info) with a real slot storage path that contains a data-table
     * JSON, and a project workbench. Its toolbar row is therefore composed as a harness that
     * mirrors the UI's {@code buildToolBarGroups} exactly (same group IDs, tiers, labels,
     * tooltips, icons, and item types): the Export menu is built by the real shared helper
     * {@link JIPipeDesktopDataTableToolBarGroups#buildExportMenu}, the Enable previews toggle
     * reads and writes the real application setting, and the preview size zoom control is the real
     * component. Only the runnables are stubs (they would open file choosers and dialogs), and
     * the hosted search row below the toolbar is reproduced as-is.
     */
    private static void runCoreConsumersMode(Path outputDir) throws Exception {
        // The parameter table editor reads the parameter type registry (columns and cell
        // editors), which requires the JIPipe runtime
        JIPipe.ensureInstance();
        JFrame[] windowHolder = new JFrame[1];

        SwingUtilities.invokeAndWait(() -> {
            ParameterTable parameterTable = new ParameterTable();
            ParameterTable.ParameterColumn nameColumn = new ParameterTable.ParameterColumn();
            nameColumn.setFieldClass(String.class);
            nameColumn.setKey("name");
            nameColumn.setName("Name");
            nameColumn.setDescription("A sample column");
            parameterTable.addColumn(nameColumn, "First parameter set");
            ParameterTable.ParameterColumn valueColumn = new ParameterTable.ParameterColumn();
            valueColumn.setFieldClass(Double.class);
            valueColumn.setKey("value");
            valueColumn.setName("Value");
            valueColumn.setDescription("A sample numeric column");
            parameterTable.addColumn(valueColumn, 10.0);
            parameterTable.addRow(new ArrayList<>(List.of("Parameter set 1", 1.0)));
            parameterTable.addRow(new ArrayList<>(List.of("Parameter set 2", 2.0)));
            parameterTable.addRow(new ArrayList<>(List.of("Parameter set 3", 3.0)));
            JIPipeManualParameterAccess access = JIPipeManualParameterAccess.builder()
                    .setSource(new JIPipeParameterCollection() {
                        private final ParameterChangedEventEmitter changedEventEmitter = new ParameterChangedEventEmitter();
                        private final ParameterStructureChangedEventEmitter structureChangedEventEmitter = new ParameterStructureChangedEventEmitter();
                        private final ParameterUIChangedEventEmitter uiChangedEventEmitter = new ParameterUIChangedEventEmitter();

                        @Override
                        public ParameterChangedEventEmitter getParameterChangedEventEmitter() {
                            return changedEventEmitter;
                        }

                        @Override
                        public ParameterStructureChangedEventEmitter getParameterStructureChangedEventEmitter() {
                            return structureChangedEventEmitter;
                        }

                        @Override
                        public ParameterUIChangedEventEmitter getParameterUIChangedEventEmitter() {
                            return uiChangedEventEmitter;
                        }
                    })
                    .setKey("parameter-table")
                    .setName("Parameter table")
                    .setFieldClass(ParameterTable.class)
                    .setGetter(() -> parameterTable)
                    .setSetter(value -> false)
                    .build();
            ParameterTableEditorWindow window = ParameterTableEditorWindow.getInstance(
                    new StubDesktopWorkbench(), null, access, parameterTable, null);
            windowHolder[0] = window;
        });
        applySizeAndSettle(windowHolder[0], 1024, 768);
        captureContentPane(windowHolder[0], outputDir.resolve("parameter-table-editor-wide.png"));
        applySizeAndSettle(windowHolder[0], 560, 768);
        captureContentPane(windowHolder[0], outputDir.resolve("parameter-table-editor-narrow.png"));
        SwingUtilities.invokeAndWait(() -> windowHolder[0].dispose());

        // The result slot table toolbar harness
        JFrame[] frameHolder = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            JIPipeDesktopToolBar toolBar = buildResultSlotTableLikeToolBar();
            JPanel menuContainerPanel = new JPanel();
            menuContainerPanel.setLayout(new BoxLayout(menuContainerPanel, BoxLayout.Y_AXIS));
            menuContainerPanel.add(toolBar);
            JToolBar searchToolbar = new JToolBar();
            searchToolbar.setFloatable(false);
            menuContainerPanel.add(Box.createVerticalStrut(8));
            menuContainerPanel.add(searchToolbar);
            JIPipeDesktopSearchTextField searchTextField = new JIPipeDesktopSearchTextField();
            searchTextField.addButton("Open expression editor",
                    JIPipe.RESOURCES.getIcon16("actions/insert-math-expression.png"), searchField -> {
                    });
            searchToolbar.add(searchTextField);

            JFrame frame = new JFrame("Result slot table toolbar screenshot driver");
            // Undecorated: the X11 peer would paint its title bar over the top of the content
            // (the frame reports no insets there), which corrupts the printAll capture
            frame.setUndecorated(true);
            frame.setLayout(new BorderLayout());
            frame.add(menuContainerPanel, BorderLayout.NORTH);
            frame.add(new JLabel("Data table of the result slot", SwingConstants.CENTER), BorderLayout.CENTER);
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setLocation(50, 50);
            frame.setVisible(true);
            frameHolder[0] = frame;
        });
        applySizeAndSettle(frameHolder[0], 1200, 400);
        capture(frameHolder[0], outputDir.resolve("result-slot-table-wide.png"));
        applySizeAndSettle(frameHolder[0], 520, 400);
        capture(frameHolder[0], outputDir.resolve("result-slot-table-narrow.png"));
        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());
    }

    /**
     * Composes the toolbar row of the result slot table UI like its
     * {@code buildToolBarGroups} does: the Data group (Open directory), the Table group
     * (Fit columns, Compact columns, the Enable previews toggle, the preview size zoom control), and the
     * single Export menu built by the real shared helper. This is a harness: the runnables
     * are stubs because the real UI needs a data slot with a real storage path.
     */
    private static JIPipeDesktopToolBar buildResultSlotTableLikeToolBar() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);

        JIPipeDesktopToolBar.Group data = toolBar.getOrCreateGroup("data", "Data", JIPipeDesktopToolBarSolver.Tier.PRIMARY);
        data.addAction(JIPipeDesktopToolBarAction.button("Open directory",
                "Opens the directory that contains the displayed results",
                JIPipe.RESOURCES.getIcon16("actions/folder-open.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group table = toolBar.getOrCreateGroup("table", "Table", JIPipeDesktopToolBarSolver.Tier.TERTIARY);
        table.addAction(JIPipeDesktopToolBarAction.button("Fit columns",
                "Fits the table columns to their contents",
                JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), () -> {
                }));
        table.addAction(JIPipeDesktopToolBarAction.button("Compact columns",
                "Auto-size columns to the default size",
                JIPipe.RESOURCES.getIcon16("actions/view-compact.png"), () -> {
                }));
        table.addAction(JIPipeDesktopToolBarAction.toggle("Enable previews",
                "Allows to toggle previews on and off",
                JIPipe.RESOURCES.getIcon16("actions/zoom.png"),
                JIPipeGeneralDataApplicationSettings.getInstance().isGenerateResultPreviews(),
                toggle -> JIPipeGeneralDataApplicationSettings.getInstance().setGenerateResultPreviews(toggle.isSelected())));
        table.addAction(JIPipeDesktopToolBarAction.zoomControl(new JIPipeDesktopDataPreviewControlUI()));

        JIPipeDesktopDataTableToolBarGroups.buildExportMenu(toolBar, () -> {
            List<JMenuItem> items = new ArrayList<>();
            items.add(UIUtils.createMenuItem("As files", "Exports all data as files named according to annotations",
                    JIPipe.RESOURCES.getIcon16("actions/document-export.png"), () -> {
                    }));
            items.add(null);
            items.add(UIUtils.createMenuItem("To CSV/Excel", "Exports the text annotations as table",
                    JIPipe.RESOURCES.getIcon16("actions/table.png"), () -> {
                    }));
            items.add(UIUtils.createMenuItem("Open as table", "Opens the text annotations as table",
                    JIPipe.RESOURCES.getIcon16("actions/open-in-new-window.png"), () -> {
                    }));
            return items;
        });

        toolBar.rebuild();
        return toolBar;
    }

    /**
     * Renders the content pane of a (decorated) frame into a PNG. Runs on the EDT. Used where
     * the captured window must keep its real decorated frame class: under Xvfb the peer paints
     * the title bar over the top of the printAll render, so the content pane is rendered
     * instead of the frame.
     */
    private static void captureContentPane(JFrame frame, Path path) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                invalidateTree(frame);
                frame.validate();
                Container contentPane = frame.getContentPane();
                BufferedImage image = new BufferedImage(Math.max(1, contentPane.getWidth()),
                        Math.max(1, contentPane.getHeight()), BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = image.createGraphics();
                contentPane.printAll(graphics);
                graphics.dispose();
                ImageIO.write(image, "png", path.toFile());
                System.out.println("Captured " + path);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * Sets the info label of a data table UI to a representative text: the label with the
     * "N rows" text is found in the component tree (the UIs update it themselves; the driver
     * only replaces the content with the same format a selection produces).
     */
    private static void setRepresentativeInfoText(Container container, String text) {
        for (Component child : container.getComponents()) {
            if (child instanceof JLabel label && label.getText() != null && label.getText().endsWith("rows")) {
                label.setText(text);
                return;
            }
            if (child instanceof Container nested) {
                setRepresentativeInfoText(nested, text);
            }
        }
    }

    /**
     * A stub workbench for the data table UI modes: the UIs only store the workbench
     * reference during construction (the project-bound listeners need a project workbench,
     * which this stub is not).
     */
    private static class StubDesktopWorkbench implements JIPipeDesktopWorkbench {
        @Override
        public JIPipeCefClientService getCefClientService() {
            return null;
        }

        @Override
        public JIPipeDesktopTabPane getDocumentTabPane() {
            return null;
        }

        @Override
        public Window getWindow() {
            return null;
        }

        @Override
        public boolean isProjectModified() {
            return false;
        }

        @Override
        public void setProjectModified(boolean oldModified) {

        }

        @Override
        public void sendStatusBarText(String text) {

        }

        @Override
        public Context getContext() {
            return null;
        }

        @Override
        public JIPipeNotificationInbox getNotificationInbox() {
            return null;
        }

        @Override
        public void showMessageDialog(String message, String title) {

        }

        @Override
        public void showErrorDialog(String message, String title) {

        }

        @Override
        public JIPipeProject getProject() {
            return null;
        }
    }

    // ==================================================================
    // Mode: dock-toolbar (dock panel toolbars, work item #1400)
    // ==================================================================

    /**
     * Renders a real {@link JIPipeDesktopDockPanel} whose left dock panel and bottom dock
     * panel each hold a PANEL-mode panel toolbar (three and two groups of buttons): the
     * toolbar must sit directly above the panel content, aligned, with no clipping. Captures
     * the wide dock and the focus view ({@code setHideToolbars(true)}): the left dock area
     * collapses with its toolbar, the bottom panel stays displayed with its toolbar hidden.
     * The panels are registered hidden, then given their panel toolbar, then activated, the
     * flow the plugin migrations use (register, set, display); the activation mounts the
     * wrappers and rebuilds the toolbars. The mode boots the JIPipe runtime (the dock panel
     * registers a shortcut scope in addNotify, which reads the shortcut settings).
     */
    private static void runDockToolBarMode(Path outputDir) throws Exception {
        // The dock panel registers a shortcut scope in addNotify, which reads the shortcut
        // settings: this mode boots the JIPipe runtime
        JIPipe.ensureInstance();
        JFrame[] frameHolder = new JFrame[1];
        JIPipeDesktopDockPanel[] dockHolder = new JIPipeDesktopDockPanel[1];

        SwingUtilities.invokeAndWait(() -> {
            JIPipeDesktopDockPanel dockPanel = new JIPipeDesktopDockPanel();
            dockPanel.setMainComponent(new JLabel("Main component", SwingConstants.CENTER));

            // The left dock panel: simple component + a PANEL-mode panel toolbar with three
            // groups (composed like the plugin operation sets that move into panel toolbars)
            JPanel leftContent = new JPanel(new BorderLayout());
            leftContent.add(new JLabel("Left dock panel content", SwingConstants.CENTER), BorderLayout.CENTER);
            JIPipeDesktopToolBar leftToolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.PANEL);
            JIPipeDesktopToolBar.Group roi = leftToolBar.getOrCreateGroup("roi", "ROI", JIPipeDesktopToolBarSolver.Tier.PRIMARY);
            roi.addAction(JIPipeDesktopToolBarAction.button("Add ROI", "Adds a ROI",
                    JIPipe.RESOURCES.getIcon16("actions/list-add.png"), () -> {
                    }));
            roi.addAction(JIPipeDesktopToolBarAction.button("Delete ROI", "Deletes the selected ROI",
                    JIPipe.RESOURCES.getIcon16("actions/list-remove.png"), () -> {
                    }));
            JIPipeDesktopToolBar.Group measure = leftToolBar.getOrCreateGroup("measure", "Measure", JIPipeDesktopToolBarSolver.Tier.SECONDARY);
            measure.addAction(JIPipeDesktopToolBarAction.button("Measure", "Measures the selected ROIs",
                    JIPipe.RESOURCES.getIcon16("actions/table.png"), () -> {
                    }));
            JIPipeDesktopToolBar.Group view = leftToolBar.getOrCreateGroup("view", "View", JIPipeDesktopToolBarSolver.Tier.TERTIARY);
            view.addAction(JIPipeDesktopToolBarAction.button("Fit", "Fits the view",
                    JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), () -> {
                    }));
            leftToolBar.rebuild();

            // The bottom dock panel: simple component + a PANEL-mode panel toolbar with two
            // groups (the bottom area does not collapse under the focus view, so its hidden
            // state is its own case)
            JPanel bottomContent = new JPanel(new BorderLayout());
            bottomContent.add(new JLabel("Bottom dock panel content", SwingConstants.CENTER), BorderLayout.CENTER);
            JIPipeDesktopToolBar bottomToolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.PANEL);
            JIPipeDesktopToolBar.Group table = bottomToolBar.getOrCreateGroup("table", "Table", JIPipeDesktopToolBarSolver.Tier.PRIMARY);
            table.addAction(JIPipeDesktopToolBarAction.button("First row", "Goes to the first row",
                    JIPipe.RESOURCES.getIcon16("actions/go-first.png"), () -> {
                    }));
            table.addAction(JIPipeDesktopToolBarAction.button("Previous row", "Goes to the previous row",
                    JIPipe.RESOURCES.getIcon16("actions/go-previous.png"), () -> {
                    }));
            table.addAction(JIPipeDesktopToolBarAction.button("Next row", "Goes to the next row",
                    JIPipe.RESOURCES.getIcon16("actions/go-next.png"), () -> {
                    }));
            JIPipeDesktopToolBar.Group export = bottomToolBar.getOrCreateGroup("export", "Export", JIPipeDesktopToolBarSolver.Tier.SECONDARY);
            export.addAction(JIPipeDesktopToolBarAction.button("Export", "Exports the table",
                    JIPipe.RESOURCES.getIcon16("actions/document-export.png"), () -> {
                    }));
            bottomToolBar.rebuild();

            // Register hidden, set the panel toolbar, then display: the activation mounts
            // the wrappers and rebuilds the toolbars (the plugin migration flow)
            dockPanel.addDockPanel("LEFT_DOCK", "Left dock", JIPipe.RESOURCES.getIcon16("actions/table.png"),
                    JIPipeDesktopDockPanel.PanelLocation.TopLeft, false, 0, leftContent);
            dockPanel.setPanelToolBar(dockPanel.getPanels().get("LEFT_DOCK"), leftToolBar);
            dockPanel.activatePanel("LEFT_DOCK", false);
            dockPanel.addDockPanel("BOTTOM_DOCK", "Bottom dock", JIPipe.RESOURCES.getIcon16("actions/go-next.png"),
                    JIPipeDesktopDockPanel.PanelLocation.BottomBottom, false, 0, bottomContent);
            dockPanel.setPanelToolBar(dockPanel.getPanels().get("BOTTOM_DOCK"), bottomToolBar);
            dockPanel.activatePanel("BOTTOM_DOCK", false);

            JFrame frame = new JFrame("Dock toolbar screenshot driver");
            // Undecorated: the X11 peer would paint its title bar over the top of the content
            // (the frame reports no insets there), which corrupts the printAll capture
            frame.setUndecorated(true);
            frame.setLayout(new BorderLayout());
            frame.add(dockPanel, BorderLayout.CENTER);
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setLocation(50, 50);
            frame.setVisible(true);
            frameHolder[0] = frame;
            dockHolder[0] = dockPanel;
        });
        applySizeAndSettle(frameHolder[0], 1200, 700);
        capture(frameHolder[0], outputDir.resolve("dock-toolbar.png"));

        // Focus view: the left dock area collapses (toolbar included); the bottom panel
        // stays displayed without its panel toolbar
        SwingUtilities.invokeAndWait(() -> dockHolder[0].setHideToolbars(true));
        applySizeAndSettle(frameHolder[0], 1200, 700);
        capture(frameHolder[0], outputDir.resolve("dock-toolbar-hidden.png"));

        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());
    }

    // ==================================================================
    // Mode: image-viewer (the legacy image viewer, work item #1400)
    // ==================================================================

    /**
     * Renders the real {@code JIPipeDesktopLegacyImageViewer} (lives in plugins/jipipe-plugin-ij;
     * loaded via reflection so this core test tree keeps no compile dependency on the plugin
     * module; run this mode with the plugin module's target/classes on the classpath) with a
     * small generated 64x64 ImagePlus, hosted exactly like the real assemblies: the viewer's
     * toolbar row at NORTH, the viewer inside a {@link JIPipeDesktopDockPanel} at CENTER, and a
     * status bar at SOUTH (the flow of {@code MaskDrawerFormData} and of the data viewer
     * window). The default plugin set (Calibration, Pixel info, LUT manager, Composite manager,
     * ROI manager, Measurement drawer) contributes its groups. Captures a wide window, a narrow
     * window (the plugin groups degrade into collapsed menus and the drawer), and the open
     * Export menu popup. The mode boots the JIPipe runtime (the viewer reads the settings
     * singletons, the dock panel registers a shortcut scope) and draws through ImageJ1 (armed by
     * the static initializer).
     */
    private static void runImageViewerMode(Path outputDir) throws Exception {
        JIPipe.ensureInstance();
        JFrame[] frameHolder = new JFrame[1];

        SwingUtilities.invokeAndWait(() -> {
            try {
                // The viewer and its plugins live in plugins/jipipe-plugin-ij: reflection keeps
                // this core test tree compile-independent of the plugin module
                Class<?> viewerClass = Class.forName("org.hkijena.jipipe.plugins.imageviewer.legacy.JIPipeDesktopLegacyImageViewer");
                List<Class<?>> pluginTypes = new ArrayList<>();
                for (String pluginClassName : List.of(
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.CalibrationPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.PixelInfoPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.LUTManagerPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.CompositeManagerPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.roimanager.ROIManagerPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.maskdrawer.MeasurementDrawerPlugin2D")) {
                    pluginTypes.add(Class.forName(pluginClassName));
                }
                Object viewer = viewerClass.getConstructor(JIPipeDesktopWorkbench.class, List.class, JIPipeDesktopDataViewer.class, Map.class)
                        .newInstance(new JIPipeDesktopDummyWorkbench(), pluginTypes, null, new HashMap<>());

                // A small deterministic test image (diagonal gradient)
                ByteProcessor processor = new ByteProcessor(64, 64);
                for (int y = 0; y < 64; y++) {
                    for (int x = 0; x < 64; x++) {
                        processor.putPixelValue(x, y, (x * 4 + y) % 256);
                    }
                }
                ImagePlus imagePlus = new ImagePlus("Dummy", processor);

                // The real assembly flow: dock and status bar first, then the toolbar, then the
                // image (refreshFormPanel needs the dock panel)
                JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
                JIPipeDesktopDockPanel dockPanel = new JIPipeDesktopDockPanel();
                JToolBar statusBar = new JToolBar();
                statusBar.setFloatable(false);
                viewerClass.getMethod("buildDock", JIPipeDesktopDockPanel.class).invoke(viewer, dockPanel);
                viewerClass.getMethod("buildStatusBar", JToolBar.class).invoke(viewer, statusBar);
                viewerClass.getMethod("buildToolBar", JIPipeDesktopToolBar.class).invoke(viewer, toolBar);
                viewerClass.getMethod("setImagePlus", ImagePlus.class).invoke(viewer, imagePlus);
                toolBar.rebuild();
                dockPanel.setMainComponent((JComponent) viewer);

                JFrame frame = new JFrame("Image viewer screenshot driver");
                // Undecorated: the X11 peer would paint its title bar over the top of the content
                // (the frame reports no insets there), which corrupts the printAll capture
                frame.setUndecorated(true);
                frame.setLayout(new BorderLayout());
                frame.add(toolBar, BorderLayout.NORTH);
                frame.add(dockPanel, BorderLayout.CENTER);
                frame.add(statusBar, BorderLayout.SOUTH);
                frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
                frame.setLocation(50, 50);
                frame.setVisible(true);
                frameHolder[0] = frame;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        applySizeAndSettle(frameHolder[0], 1200, 700);
        capture(frameHolder[0], outputDir.resolve("image-viewer-wide.png"));
        applySizeAndSettle(frameHolder[0], 560, 700);
        capture(frameHolder[0], outputDir.resolve("image-viewer-narrow.png"));

        // The Export menu popup at the wide size: the single Export button with the merged
        // items of the former Image, Snapshot, and Animation bands, with the ImageJ submenu
        // open (raw/rendered rows)
        applySizeAndSettle(frameHolder[0], 1200, 700);
        SwingUtilities.invokeAndWait(() -> {
            JButton exportButton = findButtonByTooltip(frameHolder[0], "Export");
            if (exportButton == null) {
                throw new IllegalStateException("The Export menu button is not on the row");
            }
            exportButton.dispatchEvent(new MouseEvent(exportButton, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0,
                    exportButton.getWidth() / 2, exportButton.getHeight() / 2, 1, false, MouseEvent.BUTTON1));
        });
        settle();
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu popup = findVisiblePopup(frameHolder[0]);
            if (popup == null) {
                throw new IllegalStateException("The Export menu popup did not open");
            }
            JMenu imageJMenu = findSubMenuByLabel(popup, "ImageJ");
            if (imageJMenu == null) {
                throw new IllegalStateException("The ImageJ submenu is missing");
            }
            imageJMenu.setPopupMenuVisible(true);
        });
        settle();
        capture(frameHolder[0], outputDir.resolve("image-viewer-export-menu.png"));

        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());
    }

    // ==================================================================
    // Mode: panel-toolbars (the plugin dock panel toolbars, work item #1400)
    // ==================================================================

    /**
     * Renders the real {@code JIPipeDesktopLegacyImageViewer} (same reflection setup as the
     * image-viewer mode) with the default plugin set plus the Mask drawer, hosted exactly like the
     * real assemblies: the viewer's toolbar row at NORTH, the viewer inside a
     * {@link JIPipeDesktopDockPanel} at CENTER, and a status bar at SOUTH. The dock assembly runs
     * first, then the image (refreshFormPanel registers the plugin panels and hands each panel its
     * PANEL-mode panel toolbar), then the plugin panels are displayed one after another: the
     * activation mounts the panel toolbar directly above the panel content, and the main row keeps
     * only the view and export groups (the plugin groups moved into the panel toolbars). Captures
     * the ROI panel and the Mask panel, both wide (a wide right dock area, since the panel
     * toolbars never collapse) and narrow (a ~600 px right dock area, which exercises the
     * panel toolbar's wrap onto additional rows instead of clipping). The mode boots the
     * JIPipe runtime (settings singletons, dock shortcut scope) and draws through ImageJ1
     * (armed by the static initializer).
     */
    private static void runPanelToolBarsMode(Path outputDir) throws Exception {
        JIPipe.ensureInstance();
        JFrame[] frameHolder = new JFrame[1];
        JIPipeDesktopDockPanel[] dockHolder = new JIPipeDesktopDockPanel[1];

        SwingUtilities.invokeAndWait(() -> {
            try {
                // The viewer and its plugins live in plugins/jipipe-plugin-ij: reflection keeps
                // this core test tree compile-independent of the plugin module
                Class<?> viewerClass = Class.forName("org.hkijena.jipipe.plugins.imageviewer.legacy.JIPipeDesktopLegacyImageViewer");
                List<Class<?>> pluginTypes = new ArrayList<>();
                for (String pluginClassName : List.of(
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.CalibrationPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.PixelInfoPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.LUTManagerPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.CompositeManagerPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.roimanager.ROIManagerPlugin2D",
                        "org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.maskdrawer.MaskDrawerPlugin2D")) {
                    pluginTypes.add(Class.forName(pluginClassName));
                }
                Object viewer = viewerClass.getConstructor(JIPipeDesktopWorkbench.class, List.class, JIPipeDesktopDataViewer.class, Map.class)
                        .newInstance(new JIPipeDesktopDummyWorkbench(), pluginTypes, null, new HashMap<>());

                // A small deterministic test image (diagonal gradient)
                ByteProcessor processor = new ByteProcessor(64, 64);
                for (int y = 0; y < 64; y++) {
                    for (int x = 0; x < 64; x++) {
                        processor.putPixelValue(x, y, (x * 4 + y) % 256);
                    }
                }
                ImagePlus imagePlus = new ImagePlus("Dummy", processor);

                // The real assembly flow: dock and status bar first, then the toolbar, then the
                // image (refreshFormPanel needs the dock panel and registers the plugin panels
                // with their panel toolbars)
                JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
                JIPipeDesktopDockPanel dockPanel = new JIPipeDesktopDockPanel();
                JToolBar statusBar = new JToolBar();
                statusBar.setFloatable(false);
                viewerClass.getMethod("buildDock", JIPipeDesktopDockPanel.class).invoke(viewer, dockPanel);
                viewerClass.getMethod("buildStatusBar", JToolBar.class).invoke(viewer, statusBar);
                viewerClass.getMethod("buildToolBar", JIPipeDesktopToolBar.class).invoke(viewer, toolBar);
                viewerClass.getMethod("setImagePlus", ImagePlus.class).invoke(viewer, imagePlus);
                toolBar.rebuild();
                dockPanel.setMainComponent((JComponent) viewer);

                JFrame frame = new JFrame("Panel toolbars screenshot driver");
                // Undecorated: the X11 peer would paint its title bar over the top of the content
                // (the frame reports no insets there), which corrupts the printAll capture
                frame.setUndecorated(true);
                frame.setLayout(new BorderLayout());
                frame.add(toolBar, BorderLayout.NORTH);
                frame.add(dockPanel, BorderLayout.CENTER);
                frame.add(statusBar, BorderLayout.SOUTH);
                frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
                frame.setLocation(50, 50);
                frame.setVisible(true);
                frameHolder[0] = frame;
                dockHolder[0] = dockPanel;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        applySizeAndSettle(frameHolder[0], 1750, 700);

        // A wider right dock area: the panel toolbars never collapse (PANEL mode), so the
        // captures should show as many of the plugin groups as a realistically sized dock fits
        SwingUtilities.invokeAndWait(() -> dockHolder[0].setRightPanelWidth(900));

        // Display the plugin panels one after another: each activation mounts the panel's panel
        // toolbar above the panel content (wrapWithPanelToolBar)
        activateDockPanelByName(dockHolder[0], "2D ROI");
        applySizeAndSettle(frameHolder[0], 1750, 700);
        capture(frameHolder[0], outputDir.resolve("panel-toolbars-roi-panel.png"));

        // A narrow right dock area: the panel toolbar wraps onto additional rows instead of
        // clipping at the dock's width
        SwingUtilities.invokeAndWait(() -> dockHolder[0].setRightPanelWidth(600));
        applySizeAndSettle(frameHolder[0], 1750, 700);
        capture(frameHolder[0], outputDir.resolve("panel-toolbars-roi-panel-narrow.png"));

        activateDockPanelByName(dockHolder[0], "Settings");
        SwingUtilities.invokeAndWait(() -> dockHolder[0].setRightPanelWidth(900));
        applySizeAndSettle(frameHolder[0], 1750, 700);
        capture(frameHolder[0], outputDir.resolve("panel-toolbars-mask-panel.png"));

        SwingUtilities.invokeAndWait(() -> dockHolder[0].setRightPanelWidth(600));
        applySizeAndSettle(frameHolder[0], 1750, 700);
        capture(frameHolder[0], outputDir.resolve("panel-toolbars-mask-panel-narrow.png"));

        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());
    }

    /**
     * Activates the dock panel with the given display name (the panels are registered under
     * implementation IDs; the display name is what the plugin declares).
     */
    private static void activateDockPanelByName(JIPipeDesktopDockPanel dockPanel, String name) {
        for (JIPipeDesktopDockPanel.Panel panel : dockPanel.getPanels().values()) {
            if (name.equals(panel.getName())) {
                dockPanel.activatePanel(panel.getId(), true);
                return;
            }
        }
        throw new IllegalStateException("No dock panel named " + name);
    }

    // ==================================================================
    // Mode: island (the island design of the adaptive toolbar, work item #1400 rounds 5-6)
    // ==================================================================

    /**
     * Renders a {@link JIPipeDesktopToolBar} with the island design applied (the theme window
     * background strip, one white chip per group, the fixed side paddings, the 6 px chip gap,
     * and the unboxed drawer chevron) on a top-level window with the theme window background,
     * like the data viewer window's main toolbar (whose composition is data-type-conditional;
     * this mode builds a fixed representative set in the spirit of that host). The groups:
     * the Data anchor group (plain buttons plus the row indicator), the Cache group (a menu
     * button and a toggle among plain buttons), the Display group (plain buttons), the View
     * group (a toggle among plain buttons), the menu-only Import/Export group (its permanent
     * collapsed menu button), and the Zoom group hosting a {@link JIPipeDesktopZoomControlUI}
     * (the island shed case: the control sheds its own border because the chip supplies it).
     * The three capture widths mirror the round-5/6 /tmp harness's intent: wide (every group
     * expanded on one row), narrow (a lower-tier group has collapsed into its chip's
     * collapsed menu button, nothing in the drawer yet), and very narrow (several groups have
     * degraded into the drawer, the chevron appears unboxed on the strip). Report only: the
     * driver prints the chosen window widths and the per-group states it derives from the
     * composed row; a controller eyeballs the PNGs. No JIPipe runtime is needed: the theme,
     * the action factories, and the plain zoom control all work without it (the island shed is
     * applied by the design at compose time, on the EDT).
     */
    private static void runIslandMode(Path outputDir) throws Exception {
        JFrame[] frameHolder = new JFrame[1];
        JIPipeDesktopToolBar[] toolBarHolder = new JIPipeDesktopToolBar[1];

        SwingUtilities.invokeAndWait(() -> {
            JIPipeDesktopToolBar toolBar = buildIslandLikeToolBar();
            JFrame frame = new JFrame("Island toolbar screenshot driver");
            // Undecorated: the X11 peer would paint its title bar over the top of the content
            // (the frame reports no insets there), which corrupts the printAll capture
            frame.setUndecorated(true);
            // The island design paints the theme window background itself; the filler below
            // carries the same window background so the strip sits on the real window color
            frame.getContentPane().setBackground(ThemeUtils.getCurrentStyle().getWindowBackground());
            frame.setLayout(new BorderLayout());
            frame.add(toolBar, BorderLayout.NORTH);
            frame.add(new JLabel("Viewer content", SwingConstants.CENTER), BorderLayout.CENTER);
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setSize(1400, 400);
            frame.setLocation(50, 50);
            frame.setVisible(true);
            frameHolder[0] = frame;
            toolBarHolder[0] = toolBar;
        });

        applySizeAndSettle(frameHolder[0], 1400, 400);
        captureIslandRowState(frameHolder[0], toolBarHolder[0]);
        capture(frameHolder[0], outputDir.resolve("island-wide.png"));

        applySizeAndSettle(frameHolder[0], 900, 400);
        captureIslandRowState(frameHolder[0], toolBarHolder[0]);
        capture(frameHolder[0], outputDir.resolve("island-narrow.png"));

        applySizeAndSettle(frameHolder[0], 270, 400);
        captureIslandRowState(frameHolder[0], toolBarHolder[0]);
        capture(frameHolder[0], outputDir.resolve("island-drawer.png"));

        System.out.println("Island mode done: island-wide.png (1400 px), island-narrow.png"
                + " (900 px), island-drawer.png (270 px) in " + outputDir);
        SwingUtilities.invokeAndWait(() -> frameHolder[0].dispose());
    }

    /**
     * Assembles the island toolbar as a fixed representative set in the spirit of the data
     * viewer window's main toolbar (whose composition is data-type-conditional and differs
     * from this set): the Data anchor group (plain buttons plus the row indicator), the
     * Cache group (a menu button and a toggle among plain buttons), the Display group (plain
     * buttons), the View group (a toggle among plain buttons), the menu-only Import/Export
     * group (its collapsed menu button is on the row at every width), and the Zoom group (a
     * plain {@link JIPipeDesktopZoomControlUI}; the island design sheds its control border
     * at compose time, the chip being the border there). The group set is sized so the three
     * capture widths exercise the three solver states (all expanded, a collapsed group,
     * groups in the drawer). The island design is applied on the EDT (the same thread the
     * mode runs on): an on-EDT {@code setDesign} applies the visual state and recomposes the
     * row immediately; the explicit {@code rebuild()} re-solves the groups for the current
     * width, mirroring the {@code buildCacheBrowserLikeToolBar} style of the toolbar mode.
     */
    private static JIPipeDesktopToolBar buildIslandLikeToolBar() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);

        JIPipeDesktopToolBar.Group data = toolBar.getOrCreateGroup("data", "Data", JIPipeDesktopToolBarSolver.Tier.ANCHOR);
        data.addAction(JIPipeDesktopToolBarAction.button("Previous", "Goes to the previous data item",
                JIPipe.RESOURCES.getIcon16("actions/caret-up.png"), () -> {
                }));
        data.addAction(JIPipeDesktopToolBarAction.indicator("Row 1/1234", "More options"));
        data.addAction(JIPipeDesktopToolBarAction.button("Next", "Goes to the next data item",
                JIPipe.RESOURCES.getIcon16("actions/caret-down.png"), () -> {
                }));
        data.addAction(JIPipeDesktopToolBarAction.button("Refresh", "Refreshes the displayed data",
                JIPipe.RESOURCES.getIcon16("actions/view-refresh.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group cache = toolBar.getOrCreateGroup("cache", "Cache", JIPipeDesktopToolBarSolver.Tier.PRIMARY);
        cache.addAction(JIPipeDesktopToolBarAction.menuButton("Update cache",
                "Updates the cache of the data source",
                JIPipe.RESOURCES.getIcon16("actions/database.png"),
                new JMenuItem("Update cache"),
                new JMenuItem("Cache intermediate results")));
        cache.addAction(JIPipeDesktopToolBarAction.toggle("Auto refresh",
                "Refreshes the data automatically when the source changes",
                JIPipe.RESOURCES.getIcon16("actions/view-refresh.png"), true, toggle -> {
                }));
        cache.addAction(JIPipeDesktopToolBarAction.button("Trace",
                "Shows all predecessors of this data if available",
                JIPipe.RESOURCES.getIcon16("actions/footsteps.png"), () -> {
                }));
        cache.addAction(JIPipeDesktopToolBarAction.button("Clear cache",
                "Clears the cache of the data source",
                JIPipe.RESOURCES.getIcon16("actions/clear-brush.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group display = toolBar.getOrCreateGroup("display", "Display", JIPipeDesktopToolBarSolver.Tier.SECONDARY);
        display.addAction(JIPipeDesktopToolBarAction.button("Invert", "Inverts the image",
                JIPipe.RESOURCES.getIcon16("actions/color-mode-invert-image.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Rotate", "Rotates the image",
                JIPipe.RESOURCES.getIcon16("actions/rotate-right.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Mirror", "Mirrors the image",
                JIPipe.RESOURCES.getIcon16("actions/mirror-symmetry.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Sharpen", "Sharpens the image",
                JIPipe.RESOURCES.getIcon16("actions/image-sharpen.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Denoise", "Denoises the image",
                JIPipe.RESOURCES.getIcon16("actions/image-denoise.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Crop", "Crops the image",
                JIPipe.RESOURCES.getIcon16("actions/image-crop.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Adjust", "Adjusts the image brightness and contrast",
                JIPipe.RESOURCES.getIcon16("actions/image-adjust.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Auto adjust", "Adjusts the image automatically",
                JIPipe.RESOURCES.getIcon16("actions/image-auto-adjust.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Filter", "Opens the filter menu",
                JIPipe.RESOURCES.getIcon16("actions/image-filter.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Straighten", "Straightens the image",
                JIPipe.RESOURCES.getIcon16("actions/image-straighten.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Red eye", "Removes red eyes",
                JIPipe.RESOURCES.getIcon16("actions/image-red-eye.png"), () -> {
                }));
        display.addAction(JIPipeDesktopToolBarAction.button("Portrait", "Switches the portrait mode",
                JIPipe.RESOURCES.getIcon16("actions/image-portrait.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group view = toolBar.getOrCreateGroup("view", "View", JIPipeDesktopToolBarSolver.Tier.SECONDARY, 1);
        view.addAction(JIPipeDesktopToolBarAction.button("Fit", "Fits the view to the data",
                JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), () -> {
                }));
        view.addAction(JIPipeDesktopToolBarAction.toggle("Show grid", "Toggles the grid overlay",
                JIPipe.RESOURCES.getIcon16("actions/view-grid.png"), false, toggle -> {
                }));
        view.addAction(JIPipeDesktopToolBarAction.button("Overlay", "Toggles the data overlay",
                JIPipe.RESOURCES.getIcon16("actions/layer-group.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group io = toolBar.getOrCreateGroup("io", "Import/Export", JIPipeDesktopToolBarSolver.Tier.TERTIARY);
        io.setMenuOnly(true);
        io.addAction(JIPipeDesktopToolBarAction.button("Import", "Imports the data from a file",
                JIPipe.RESOURCES.getIcon16("actions/document-import.png"), () -> {
                }));
        io.addAction(JIPipeDesktopToolBarAction.button("Export", "Exports the data to a file",
                JIPipe.RESOURCES.getIcon16("actions/document-export.png"), () -> {
                }));

        JIPipeDesktopToolBar.Group zoom = toolBar.getOrCreateGroup("zoom", "Zoom", JIPipeDesktopToolBarSolver.Tier.TERTIARY, 1);
        // A plain control with a stub binding (status text, no behavior): the island shed and
        // the chip geometry are what the captures show, not the zoom behavior
        JIPipeDesktopZoomControlUI zoomControl = new JIPipeDesktopZoomControlUI(new JIPipeDesktopZoomControlUI.Binding() {
            @Override
            public double getZoom() {
                return 1.0;
            }

            @Override
            public void setZoom(double zoom) {
            }

            @Override
            public void zoomIn() {
            }

            @Override
            public void zoomOut() {
            }

            @Override
            public String getStatusText() {
                return "100%";
            }

            @Override
            public void populateMenu(JPopupMenu menu) {
                menu.add(new JMenuItem("50%"));
                menu.add(new JMenuItem("100%"));
                menu.add(new JMenuItem("200%"));
            }
        });
        zoom.addAction(JIPipeDesktopToolBarAction.zoomControl(zoomControl));

        // The island design: applied on the EDT (this method runs on the EDT), so the visual
        // apply and the first compose are immediate, then the explicit rebuild re-solves the
        // row for the current width
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        toolBar.rebuild();
        return toolBar;
    }

    /**
     * Prints the island row state at the current width (report only, no assertions): the
     * toolbar's width and insets, and each group's solved presentation (derived from the
     * chip cards and the unboxed entries actually on the row).
     */
    private static void captureIslandRowState(JFrame frame, JIPipeDesktopToolBar toolBar) throws Exception {
        Object[] out = new Object[3];
        SwingUtilities.invokeAndWait(() -> {
            try {
                out[0] = toolBar.getWidth();
                out[1] = toolBar.getInsets();
                out[2] = describeIslandRow(toolBar);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        Insets insets = (Insets) out[1];
        List<String> states = (List<String>) out[2];
        StringBuilder text = new StringBuilder();
        text.append("Island row at frame width " + frame.getWidth()
                + " (toolbar width " + out[0] + ", insets left=" + insets.left + " right=" + insets.right + ") ");
        for (int i = 0; i < states.size(); i++) {
            if (i > 0) {
                text.append("; ");
            }
            text.append(states.get(i));
        }
        System.out.println(text);
    }

    /**
     * Describes each group's presentation on the island row from the composed components:
     * a chip card holding the group's content counts as on the row, the zoom group's chipped
     * control counts as the shed case, and a group with no chip card on the row (while the
     * chevron is up) is in the drawer. Runs on the EDT.
     */
    private static List<String> describeIslandRow(JIPipeDesktopToolBar toolBar) {
        // The row panel is the toolbar's first child (BorderLayout.CENTER, added in the
        // toolbar's constructor and never removed); a structural change that breaks this
        // invariant must fail loudly at this cast, not as silently wrong state labels
        JPanel rowPanel = (JPanel) toolBar.getComponent(0);
        boolean chevronOnRow = false;
        for (Component rowEntry : rowPanel.getComponents()) {
            if (rowEntry instanceof JButton button && button.getToolTipText() != null
                    && button.getToolTipText().endsWith("more group(s)")) {
                chevronOnRow = true;
            }
        }
        List<String> states = new ArrayList<>();
        for (JIPipeDesktopToolBar.Group group : toolBar.getGroups()) {
            if (!group.isVisible()) {
                continue;
            }
            states.add(group.getLabel() + " " + islandGroupState(rowPanel, group, chevronOnRow));
        }
        return states;
    }

    /**
     * @return the solved presentation of the group on the row: "EXPANDED" (its chip card holds
     * the expanded wrapper; the zoom group reads as the shed case), "COLLAPSED_MENU" (its chip
     * card holds the collapsed menu button), or "DRAWER" (no chip card on the row while the
     * chevron is up)
     */
    private static String islandGroupState(JPanel rowPanel, JIPipeDesktopToolBar.Group group, boolean chevronOnRow) {
        for (Component rowEntry : rowPanel.getComponents()) {
            // The island chip card: a BorderLayout panel around exactly one entry
            if (rowEntry instanceof JPanel card && card.getLayout() instanceof BorderLayout
                    && card.getComponents().length == 1) {
                Component content = card.getComponent(0);
                if (isGroupContent(group, content)) {
                    if (content instanceof JButton) {
                        return "COLLAPSED_MENU";
                    }
                    return isZoomGroup(group) ? "EXPANDED (zoom chip, shed)" : "EXPANDED";
                }
            }
        }
        return chevronOnRow ? "DRAWER" : "OFF_ROW";
    }

    private static boolean isZoomGroup(JIPipeDesktopToolBar.Group group) {
        return group.getItems().stream()
                .anyMatch(item -> item.getFirstComponent() instanceof JIPipeDesktopZoomControlUI);
    }

    /**
     * @return true when the row entry's content is the group's expanded wrapper or collapsed
     * menu button, matched by the items' components (the wrapper's children) and by the
     * collapsed button's tooltip (the group label)
     */
    private static boolean isGroupContent(JIPipeDesktopToolBar.Group group, Component content) {
        if (content instanceof JButton button && group.getLabel().equals(button.getToolTipText())
                && button.getIcon() != null) {
            return true;
        }
        if (content instanceof JPanel panel) {
            for (JIPipeDesktopToolBar.Item item : group.getItems()) {
                Component first = item.getFirstComponent();
                if (first == null) {
                    continue;
                }
                // The expanded wrapper holds the items' components. The zoom group's wrapper
                // holds the control itself; match it by class (the island shed changes its
                // border, not its type)
                for (Component child : panel.getComponents()) {
                    if (child == first || (first instanceof JIPipeDesktopZoomControlUI
                            && child instanceof JIPipeDesktopZoomControlUI)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // ==================================================================
    // Component tree helpers
    // ==================================================================

    /**
     * Finds a button by its tooltip. The round-3 row buttons are icon-only (the label moved
     * to the tooltip), so the collapsed-menu buttons of a toolbar are located by tooltip,
     * like {@link #findChevron}.
     */
    private static JButton findButtonByTooltip(Container container, String tooltip) {
        for (Component child : container.getComponents()) {
            if (child instanceof JButton button && tooltip.equals(button.getToolTipText())) {
                return button;
            }
            if (child instanceof Container nested) {
                JButton result = findButtonByTooltip(nested, tooltip);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }

    /**
     * @return the chevron button (identified by its drawer-count tooltip), or null
     */
    private static JButton findChevron(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JButton button && button.getToolTipText() != null
                    && button.getToolTipText().endsWith("more group(s)")) {
                return button;
            }
            if (child instanceof Container nested) {
                JButton result = findChevron(nested);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }

    /**
     * Finds the submenu with the given label in a popup (top level or nested)
     */
    private static JMenu findSubMenuByLabel(Container container, String label) {
        for (Component child : container.getComponents()) {
            if (child instanceof JMenu menu && label.equals(menu.getText())) {
                return menu;
            }
            if (child instanceof Container nested) {
                JMenu result = findSubMenuByLabel(nested, label);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }

    private static boolean containsComboBox(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JComboBox) {
                return true;
            }
            if (child instanceof Container nested && containsComboBox(nested)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return the first visible popup menu in the frame or any helper window (lightweight
     * popups live in the frame's root pane, heavyweight ones in their own window), or null
     */
    private static JPopupMenu findVisiblePopup(JFrame frame) {
        JPopupMenu popup = findVisiblePopupInContainer(frame);
        if (popup != null) {
            return popup;
        }
        for (Window window : Window.getWindows()) {
            popup = findVisiblePopupInContainer(window);
            if (popup != null) {
                return popup;
            }
        }
        return null;
    }

    private static JPopupMenu findVisiblePopupInContainer(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JPopupMenu popup && popup.isVisible()) {
                return popup;
            }
            if (child instanceof Container nested) {
                JPopupMenu result = findVisiblePopupInContainer(nested);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }

    /**
     * The collapsed-menu buttons of round-3 toolbars are icon-only (the group label is the
     * tooltip), so the invoker is matched by tooltip text.
     */
    private static JPopupMenu findVisiblePopupWithInvokerTooltip(JFrame frame, String invokerTooltip) {
        JPopupMenu popup = findVisiblePopupWithInvokerTooltipIn(frame, invokerTooltip);
        if (popup != null) {
            return popup;
        }
        for (Window window : Window.getWindows()) {
            popup = findVisiblePopupWithInvokerTooltipIn(window, invokerTooltip);
            if (popup != null) {
                return popup;
            }
        }
        return null;
    }

    private static JPopupMenu findVisiblePopupWithInvokerTooltipIn(Container container, String invokerTooltip) {
        for (Component child : container.getComponents()) {
            if (child instanceof JPopupMenu popup && popup.isVisible()
                    && popup.getInvoker() instanceof AbstractButton invoker
                    && invokerTooltip.equals(invoker.getToolTipText())) {
                return popup;
            }
            if (child instanceof Container nested) {
                JPopupMenu result = findVisiblePopupWithInvokerTooltipIn(nested, invokerTooltip);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }

    /**
     * @return the submenu that mirrors a combo box (its popup holds radio rows), or null
     */
    private static JMenu findComboSubmenu(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JMenu menu && hasRadioRow(menu.getPopupMenu())) {
                return menu;
            }
            if (child instanceof Container nested) {
                JMenu result = findComboSubmenu(nested);
                if (result != null) {
                    return result;
                }
            }
        }
        return null;
    }

    private static boolean hasRadioRow(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JRadioButtonMenuItem) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsVisiblePopup(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JPopupMenu popup && popup.isVisible()) {
                return true;
            }
            if (child instanceof Container nested && containsVisiblePopup(nested)) {
                return true;
            }
        }
        return false;
    }

    private static void closeAllPopups(JFrame frame) {
        JPopupMenu popup = findVisiblePopup(frame);
        while (popup != null) {
            popup.setVisible(false);
            popup = findVisiblePopup(frame);
        }
    }
}
