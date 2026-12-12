package org.hkijena.jipipe.desktop.app.components;

import net.java.balloontip.BalloonTip;
import net.java.balloontip.styles.EdgedBalloonStyle;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeWorkbench;
import org.hkijena.jipipe.api.metadata.JIPipeAuthorMetadata;
import org.hkijena.jipipe.api.service.components.JIPipeApplicationSettingsServiceComponent;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchAccess;
import org.hkijena.jipipe.plugins.parameters.api.optional.JIPipeOptionalParameter;
import org.hkijena.jipipe.plugins.settings.application.JIPipeProjectAuthorsApplicationSettings;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.stream.Collectors;

public class JIPipeDesktopAuthorProfileButton extends JButton implements JIPipeDesktopWorkbenchAccess, JIPipeApplicationSettingsServiceComponent.ChangedEventListener {
    private final JIPipeDesktopProjectWorkbench workbench;
    private final JIPipeProjectAuthorsApplicationSettings settings;
    private BalloonTip balloonTip;

    public JIPipeDesktopAuthorProfileButton(JIPipeDesktopProjectWorkbench desktopWorkbench) {
        this.workbench = desktopWorkbench;
        this.settings = JIPipeProjectAuthorsApplicationSettings.getInstance();
        initialize();
        updateStatus();
        if (settings.isWarnNoAuthors() && settings.getProjectAuthors().isEmpty()) {
            showMissingAuthorBalloon();
        }
        JIPipe.getSettings().getChangedEventEmitter().subscribe(this);
    }

    private void updateStatus() {
        List<JIPipeAuthorMetadata> activeAuthors = settings.getProjectAuthors().stream().filter(JIPipeOptionalParameter::isEnabled).map(JIPipeOptionalParameter::getContent).collect(Collectors.toList());
        if (settings.getProjectAuthors().isEmpty() && activeAuthors.isEmpty()) {
            setText("Unknown author");
            setIcon(JIPipe.RESOURCES.getIcon16("actions/im-kick-user.png"));
        } else if (activeAuthors.isEmpty()) {
            setText("None");
            setIcon(JIPipe.RESOURCES.getIcon16("actions/im-kick-user.png"));
        } else if (activeAuthors.size() == 1) {
            String displayName = activeAuthors.get(0).getDisplayName();
            setText(StringUtils.isNullOrEmpty(displayName) ? "Unnamed author" : displayName);
            setIcon(JIPipe.RESOURCES.getIcon16("actions/icon_user.png"));
        } else {
            String displayName = activeAuthors.get(0).getDisplayName();
            setText("<html>" + (StringUtils.isNullOrEmpty(displayName) ? "Unnamed author" : displayName) + " <i>et al.</i></html>");
            setIcon(JIPipe.RESOURCES.getIcon16("actions/user-group.png"));
        }

    }

    private void initialize() {
//        JPopupMenu popupMenu = UIUtils.addPopupMenuToButton(this);
//        popupMenu.add(UIUtils.createMenuItem("Configure ...", "Configures the application-wide authors", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::showSettings));

        // Initialize tooltip
        setOpaque(false);
        initializeBalloon();
        addActionListener(e -> {
            showSettings();
        });
    }

    private void showSettings() {
        balloonTip.setVisible(false);
        workbench.openSettingsSection(SettingsScope.APPLICATION, "org.hkijena.jipipe:project-authors");
    }

    private void initializeBalloon() {
        EdgedBalloonStyle style = new EdgedBalloonStyle(UIManager.getColor("TextField.background"), ThemeUtils.getCurrentStyle().getPrimaryColor());
        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.setOpaque(false);
        content.add(UIUtils.createJLabel("Missing author information", 16), BorderLayout.NORTH);
        content.add(new JLabel("<html><strong>Please click this button to configure your author information.</strong><br/>" +
                "You only have to do this once and JIPipe will automatically add you<br/>" +
                "as author to your projects with appropriate affiliations.</html>"), BorderLayout.CENTER);
        JPanel buttons = UIUtils.boxHorizontal(
                UIUtils.createButton("Ask never", JIPipe.RESOURCES.getIcon16("actions/cancel.png"), this::disableWarning),
                UIUtils.createButton("Dismiss", JIPipe.RESOURCES.getIcon16("actions/clock.png"), this::closeBalloon),
                UIUtils.createButton("Configure", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::showSettings)
        );
        buttons.setOpaque(false);
        content.add(buttons, BorderLayout.SOUTH);
        balloonTip = new BalloonTip(
                this,
                content,
                style,
                BalloonTip.Orientation.LEFT_ABOVE,
                BalloonTip.AttachLocation.ALIGNED,
                30, 10,
                true
        );
        balloonTip.setVisible(false);

        JButton closeButton = new JButton(JIPipe.RESOURCES.getIcon16("actions/window-close.png"));
        closeButton.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        closeButton.setOpaque(false);
        balloonTip.setCloseButton(closeButton, false);
    }

    private void closeBalloon() {
        balloonTip.setVisible(false);
    }

    private void disableWarning() {
        balloonTip.setVisible(false);
        settings.setWarnNoAuthors(false);
        JIPipe.getInstance().getApplicationSettings().saveLater();
    }

    public void showMissingAuthorBalloon() {
        UIUtils.invokeMuchLater(2000, () -> {
            balloonTip.refreshLocation();
            balloonTip.setVisible(true);
            workbench.getProjectWindow().registerBalloon(balloonTip);
        });
    }

    @Override
    public JIPipeDesktopWorkbench getDesktopWorkbench() {
        return workbench;
    }

    @Override
    public JIPipeWorkbench getWorkbench() {
        return workbench;
    }

    @Override
    public void onApplicationSettingsChanged() {
        updateStatus();
    }
}
