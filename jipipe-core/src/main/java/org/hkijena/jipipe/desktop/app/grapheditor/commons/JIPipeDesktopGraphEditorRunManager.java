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

package org.hkijena.jipipe.desktop.app.grapheditor.commons;

import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.run.JIPipeRunnableWorker;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeDesktopGraphNodeUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.properties.JIPipeDesktopGraphEditorErrorPanel;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRun;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;

public abstract class JIPipeDesktopGraphEditorRunManager implements JIPipeRunnable.FinishedEventListener, JIPipeRunnable.InterruptedEventListener {
    private final JIPipeProject project;
    private final JIPipeDesktopGraphCanvasUI canvasUI;
    private final JIPipeDesktopGraphNodeUI nodeUI;
    private final JIPipeDesktopDockPanel dockPanel;
    private final boolean allowChangePanels;
    private JIPipeRunnable run;
    private JIPipeDesktopDockPanel.State savedState;
    private boolean queueMode;
    private boolean restoreDockStateRequired;

    public JIPipeDesktopGraphEditorRunManager(JIPipeProject project, JIPipeDesktopGraphCanvasUI canvasUI, JIPipeDesktopGraphNodeUI nodeUI, JIPipeDesktopDockPanel dockPanel, boolean allowChangePanels) {
        this.project = project;
        this.canvasUI = canvasUI;
        this.nodeUI = nodeUI;
        this.dockPanel = dockPanel;
        this.allowChangePanels = allowChangePanels;
        JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribe(this);
        JIPipeQueuedRunnableExecutor.getInstance().getInterruptedEventEmitter().subscribe(this);
    }

    public void run(boolean saveToDisk, boolean storeIntermediateResults, boolean excludeSelected) {
        if (run != null) {
            throw new IllegalStateException("Already scheduled a run!");
        }

        // Remember the saved state. The split ratios are zeroed: they are the user's live
        // size preference, and watching a run regularly includes dragging the log dock's
        // divider. Restoring the pre-run ratios reverted that size at run end (the log dock
        // closed with the auto-restore and reopened at the pre-run size, owner report
        // 2026-12-03, work item 1432). restoreState() skips ratios <= 0, so the live ratios
        // survive the restore; when nothing was dragged they equal the pre-run values and
        // the restore is a no-op anyway.
        savedState = getDockPanel().getCurrentState();
        savedState.setMainSplitPaneRatio(0);
        savedState.setLeftSplitPaneRatio(0);
        savedState.setRightSplitPaneRatio(0);
        queueMode = alreadyHasRunEnqueued();
        restoreDockStateRequired = (getLogPanel().isAutoShowProgress() || getLogPanel().isAutoShowResults()) && allowChangePanels;

        // Validation step
        JIPipeValidationReport report = new JIPipeValidationReport();
        createValidationReport(report, JIPipeProgressInfo.SILENT);
        if (!report.isEmpty()) {
            dockPanel.getPanelComponent(JIPipeDesktopGraphEditorUI.DOCK_ERRORS, JIPipeDesktopGraphEditorErrorPanel.class).setItems(report);
            dockPanel.activatePanel(JIPipeDesktopGraphEditorUI.DOCK_ERRORS, false);
            return;
        } else {
            dockPanel.getPanelComponent(JIPipeDesktopGraphEditorUI.DOCK_ERRORS, JIPipeDesktopGraphEditorErrorPanel.class).clearItems();
        }

        if (getLogPanel().isAutoShowProgress() && allowChangePanels) {
            // Transient: the run manager restores the previous layout when the
            // run finishes, so this must not enter the persisted layout (#1353)
            getDockPanel().activatePanel(JIPipeDesktopGraphEditorUI.DOCK_LOG, false);
        }

        // Create an enqueue the run
        run = createRun(saveToDisk, storeIntermediateResults, excludeSelected);
        JIPipeQueuedRunnableExecutor.getInstance().enqueue(run);
    }

    private boolean alreadyHasRunEnqueued() {
        JIPipeRunnable currentRun = JIPipeQueuedRunnableExecutor.getInstance().getCurrentRun();
        if (currentRun instanceof JIPipeDesktopQuickRun) {
            if (((JIPipeDesktopQuickRun) currentRun).getProject() == project) {
                return true;
            }
        }
        for (JIPipeRunnableWorker worker : JIPipeQueuedRunnableExecutor.getInstance().getQueue()) {
            if (worker.getRun() instanceof JIPipeDesktopQuickRun && ((JIPipeDesktopQuickRun) worker.getRun()).getProject() == project) {
                return true;
            }
        }
        return false;
    }

    protected abstract void createValidationReport(JIPipeValidationReport report, JIPipeProgressInfo progressInfo);

    public JIPipeProject getProject() {
        return project;
    }

    public JIPipeDesktopGraphCanvasUI getCanvasUI() {
        return canvasUI;
    }

    public JIPipeDesktopGraphNodeUI getNodeUI() {
        return nodeUI;
    }

    public JIPipeDesktopDockPanel getDockPanel() {
        return dockPanel;
    }

    protected JIPipeDesktopGraphEditorLogPanel getLogPanel() {
        return getDockPanel().getPanelComponent(JIPipeDesktopGraphEditorUI.DOCK_LOG, JIPipeDesktopGraphEditorLogPanel.class);
    }

    @Override
    public void onRunnableFinished(JIPipeRunnable.FinishedEvent event) {
        if (event.getRun() == run) {

            // Restore the saved state
            if (!queueMode) {
                if (restoreDockStateRequired) {
                    getDockPanel().restoreState(savedState);
                }

                if (getLogPanel().isAutoShowResults() && allowChangePanels) {
                    canvasUI.getSelectionManager().selectOnly(nodeUI);
                    showResults();
                }
            }
        }
    }

    protected abstract void showResults();


    @Override
    public void onRunnableInterrupted(JIPipeRunnable.InterruptedEvent event) {
        if (event.getRun() == run) {
            if (!queueMode) {
                // Restore the saved state
                if (restoreDockStateRequired) {
                    getDockPanel().restoreState(savedState);
                }

                if (getLogPanel().isAutoShowResults()) {
                    canvasUI.getSelectionManager().selectOnly(nodeUI);

                    if (event.getException() != null) {
                        dockPanel.getPanelComponent(JIPipeDesktopGraphEditorUI.DOCK_ERRORS, JIPipeDesktopGraphEditorErrorPanel.class).setItems(event.getException());
                        dockPanel.activatePanel(JIPipeDesktopGraphEditorUI.DOCK_ERRORS, false);
                    } else {
                        getDockPanel().activatePanel(JIPipeDesktopGraphEditorUI.DOCK_LOG, false);
                    }
                }
            }
        }
    }

    protected abstract JIPipeDesktopQuickRun createRun(boolean saveToDisk, boolean storeIntermediateResults, boolean excludeSelected);
}
