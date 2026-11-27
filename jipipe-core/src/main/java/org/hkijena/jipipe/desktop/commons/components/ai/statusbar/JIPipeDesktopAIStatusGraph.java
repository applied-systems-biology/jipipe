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

package org.hkijena.jipipe.desktop.commons.components.ai.statusbar;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.acp.AcpSessionActivity;
import org.hkijena.jipipe.api.acp.AcpSessionActivityState;
import org.hkijena.jipipe.api.ai.llm.activity.LLMActivityEntry;
import org.hkijena.jipipe.api.ai.llm.activity.LLMActivityPhase;
import org.hkijena.jipipe.api.ai.llm.activity.LLMActivityTracker;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityStatus;
import org.hkijena.jipipe.api.microservice.MicroserviceState;
import org.hkijena.jipipe.api.service.components.JIPipeAIServiceComponent;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPIntegration;
import org.hkijena.jipipe.desktop.app.automation.MCPStatusEvent;
import org.hkijena.jipipe.desktop.app.automation.MCPStatusEventListener;
import org.hkijena.jipipe.desktop.commons.theme.JIPipeDesktopModernThemeStyle;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * A two-row, wall-clock activity timeline for the AI features.
 *
 * <p>This component reads the rolling phase history from
 * {@link JIPipeAIServiceComponent#getLLMActivityTracker()} and renders it as a
 * timeline bar chart (left = old, right = now):</p>
 * <ul>
 *     <li><b>Top row (LLM/agent activity)</b>: bars for {@link LLMActivityPhase#Thinking}
 *         (reasoning), {@link LLMActivityPhase#Response} (content) and
 *         {@link LLMActivityPhase#ToolCall} (agent tool calls, which in this codebase are
 *         the MCP operation dispatches), each colored via
 *         {@link ThemeUtils#getNodeFillColor(float)} from the phase's hue.</li>
 *     <li><b>Bottom row (embedding server)</b>: bars for
 *         {@link LLMActivityPhase#Embedding}.</li>
 * </ul>
 * <p>
 * The visible window is the last {@link #WINDOW_MS} milliseconds; entries older
 * than the window are clipped off the left. The in-progress phase (if any) is
 * drawn from its start time up to "now" with a theme border outline.
 * </p>
 * <p>
 * Left-aligned text (mirroring {@link org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopMemoryGraph})
 * shows two measured lines: the latest AI status across features (the current
 * phase or the most recent ACP session state; see {@link #latestStatusLine}),
 * and a row of feature badges (LLM, MCP, ACP) rendered as measured chips. Both
 * lines and the compact variant's preferred height are derived
 * from the font metrics (never hardcoded pixel sizes); the status line is
 * ellipsized to the available width, and a chip that no longer fits is omitted.
 * </p>
 * <p>
 * Sizing has two variants: the compact status bar variant derives its preferred (and
 * minimum) height from the font metrics; when an explicit preferred size is set (the
 * large chart variant, e.g. the AI monitor's overview page), that chart design size is
 * honored and the minimum height stays at a legible chart height
 * ({@link #LARGE_MINIMUM_HEIGHT}) so the two timeline rows and the legend cannot
 * collapse to a text-only sliver.
 * </p>
 * <p>
 * The MCP badge is refreshed by a weak subscription to
 * {@link JIPipeDesktopMCPIntegration#STATUS_EVENTS} (the emitter is static and outlives
 * the component, so a disposed graph is collected together with its subscription) and
 * by the same 1000 ms repaint cadence as the memory graph. The ACP badge and the
 * ACP entries of the status line come from an activity supplier installed via
 * {@link #setAcpActivitySupplier(Supplier)} (the project workbench's
 * {@code getAcpActivitySnapshot()}); a null supplier means no ACP data.
 * </p>
 */
public class JIPipeDesktopAIStatusGraph extends JPanel implements MCPStatusEventListener {

    /**
     * Retained for API parallelism with the memory graph (unused by the timeline).
     */
    private static final int RESOLUTION = 100;

    /**
     * Horizontal/vertical padding around the drawn area.
     */
    private static final int PADDING = 2;

    /**
     * Text x-origin, matching the memory graph's {@code paintText}.
     */
    private static final int TEXT_X = 4;

    /**
     * Vertical gap between the two text lines.
     */
    private static final int TEXT_LINE_GAP = 1;

    /**
     * Horizontal padding inside a badge chip (a pure gap, not a text size: the
     * chip width is the measured label width plus twice this value).
     */
    private static final int CHIP_H_PADDING = 4;

    /**
     * Vertical padding inside a badge chip (a pure gap, not a text size: the
     * chip height is the font height plus twice this value).
     */
    private static final int CHIP_V_PADDING = 1;

    /**
     * Corner arc of the badge chips (a pure geometry constant).
     */
    private static final int CHIP_ARC = 6;

    /**
     * Default preferred width. The manager embeds the graph with this width.
     */
    private static final int PREFERRED_WIDTH = 200;

    /**
     * Minimum chart height of the large variant (an explicitly set preferred size selects
     * it): keeps the two timeline rows and the legend legible when the layout squeezes
     * the component below its preferred height. A pure chart widget design size (the
     * same pattern as the memory graph); the overlay text stays measured and ellipsized.
     */
    private static final int LARGE_MINIMUM_HEIGHT = 120;

    /**
     * Width of the visible wall-clock window in milliseconds. The right edge is
     * "now"; entries older than {@code now - WINDOW_MS} are clipped. 60 s is a
     * sensible default for a status-bar glance.
     */
    private static final long WINDOW_MS = 60_000L;

    private final Color lineColor;
    private final Color idleColor;
    private final Font infoFont;
    private final Timer repaintTimer;

    /**
     * Retained for API compatibility / parallelism with the memory graph; no-op.
     */
    @SuppressWarnings("unused")
    private final boolean withMaxCache;

    private boolean showLegend = false;

    /**
     * Supplies the workbench's ACP activity snapshot for the overlay: the ACP
     * badge and the ACP entries of the status line (null = no ACP data, e.g.
     * a monitor window without a project workbench). Queried on the EDT during
     * painting; the supplier must be thread-safe (the workbench's snapshot
     * read is).
     */
    private Supplier<List<AcpSessionActivity>> acpActivitySupplier;

    /**
     * Creates a new AI activity timeline graph.
     *
     * @param fontSize     the font size for the status info text
     * @param withMaxCache retained for API compatibility with the memory graph (no-op)
     */
    public JIPipeDesktopAIStatusGraph(int fontSize, boolean withMaxCache) {
        this.withMaxCache = withMaxCache;
        this.lineColor = ThemeUtils.getCurrentStyle().getBorderColor();
        this.idleColor = ThemeUtils.getCurrentStyle().getTextMuted();
        this.infoFont = new Font(Font.DIALOG, Font.PLAIN, fontSize);

        // 1000 ms repaint cadence, mirroring the memory graph (NOT the old 250 ms).
        repaintTimer = new Timer(1000, e -> {
            if (isDisplayable()) {
                UIUtils.repaintLater(this);
            } else {
                stopRepaintTimer();
            }
        });
        repaintTimer.setRepeats(true);

        // MCP indicator: weak subscription (the static emitter outlives this component).
        JIPipeDesktopMCPIntegration.STATUS_EVENTS.subscribeWeak(this);

        initialize();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void initialize() {
        setOpaque(false);
    }

    /**
     * Starts the repaint timer to update the graph display.
     */
    public void startRepaintTimer() {
        repaintTimer.start();
    }

    /**
     * Stops the repaint timer.
     */
    public void stopRepaintTimer() {
        repaintTimer.stop();
    }

    public boolean isShowLegend() {
        return showLegend;
    }

    public void setShowLegend(boolean showLegend) {
        this.showLegend = showLegend;
    }

    /**
     * Installs the ACP activity supplier (the workbench's
     * {@code getAcpActivitySnapshot()}). Null-safe: a null supplier, and a
     * supplier returning null, are treated as an empty snapshot: no ACP
     * status-line candidates and no active ACP highlight (the badge's shown
     * state comes from the capability, not from the snapshot).
     *
     * @param supplier the snapshot supplier, or null to detach ACP
     */
    public void setAcpActivitySupplier(Supplier<List<AcpSessionActivity>> supplier) {
        this.acpActivitySupplier = supplier;
    }

    /**
     * One feature's claim on the overlay's status line, compared by
     * {@link #latestStatusLine(List)}: whether the feature is currently doing
     * something and when its last activity happened.
     *
     * @param inProgress true while the feature is actively working (a phase
     *                   in flight, an ACP turn open, a permission ask pending)
     * @param recencyMs  the epoch milliseconds of the feature's last activity
     *                   (the phase's start for an in-progress phase, the ACP
     *                   record's most recent transcript entry otherwise)
     * @param text       the rendered line for this candidate
     */
    record StatusCandidate(boolean inProgress, long recencyMs, String text) {
    }

    /**
     * Selects the status line: the most recent activity across all AI
     * features. An in-progress candidate always beats a finished one,
     * regardless of recency (work happening now is what the user is watching
     * for); within a class the larger recency timestamp wins. No candidates
     * at all yields the idle line.
     *
     * @param candidates the features' current claims, never null
     * @return the selected line's text, or "AI idle" when the list is empty
     */
    static String latestStatusLine(List<StatusCandidate> candidates) {
        StatusCandidate best = null;
        for (StatusCandidate candidate : candidates) {
            if (best == null
                    || (candidate.inProgress() && !best.inProgress())
                    || (candidate.inProgress() == best.inProgress()
                        && candidate.recencyMs() >= best.recencyMs())) {
                best = candidate;
            }
        }
        return best != null ? best.text() : "AI idle";
    }

    /**
     * The preferred height for the current font: the two overlay text lines plus
     * padding, measured from the font metrics (never hardcoded).
     */
    private int computePreferredHeight() {
        FontMetrics fontMetrics = getFontMetrics(infoFont);
        return PADDING * 2 + 2 * fontMetrics.getHeight() + TEXT_LINE_GAP;
    }

    @Override
    public Dimension getPreferredSize() {
        if (isPreferredSizeSet()) {
            // Large chart variant: an explicitly set preferred size (the chart design
            // size, e.g. 400x200 on the overview page) wins over the compact
            // metrics-derived size.
            return super.getPreferredSize();
        }
        return new Dimension(PREFERRED_WIDTH, computePreferredHeight());
    }

    @Override
    public Dimension getMinimumSize() {
        if (isMinimumSizeSet()) {
            return super.getMinimumSize();
        }
        Dimension preferred = getPreferredSize();
        if (isPreferredSizeSet()) {
            // Large chart variant: never collapse below a legible chart height (the two
            // timeline rows plus the legend).
            return new Dimension(preferred.width, Math.min(preferred.height, LARGE_MINIMUM_HEIGHT));
        }
        return preferred;
    }

    @Override
    public void onMCPStatusChanged(MCPStatusEvent event) {
        // Status events arrive from background threads; marshal to the EDT.
        SwingUtilities.invokeLater(() -> UIUtils.repaintLater(this));
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2d = (Graphics2D) g.create();

        try {
            g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) {
                return;
            }

            List<LLMActivityEntry> history = null;
            LLMActivityPhase currentPhase = LLMActivityPhase.Idle;
            long phaseStartMs = 0;
            int currentTokens = 0;
            JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
            if (aiService != null) {
                LLMActivityTracker tracker = aiService.getLLMActivityTracker();
                if (tracker != null) {
                    history = tracker.getHistory();
                    currentPhase = tracker.getCurrentPhase();
                    phaseStartMs = tracker.getPhaseStartMs();
                    currentTokens = tracker.getAccumulatedTokens();
                }
            }

            long now = System.currentTimeMillis();

            // Inner drawing area (2px padding each side), matching the memory graph.
            int innerLeft = PADDING;
            int innerRight = width - PADDING;
            int innerTop = PADDING;
            int innerBottom = height - PADDING;
            int innerHeight = innerBottom - innerTop;
            if (innerHeight <= 0) {
                return;
            }
            double graphWidth = innerRight - innerLeft;

            // Two-row split: 60% LLM/agent (top), 40% embedding (bottom), with a 1px separator.
            int separatorY = innerTop + (int) Math.round(innerHeight * 0.6);
            int llmTop = innerTop;
            int llmBottom = Math.max(llmTop, separatorY - 1);
            int embTop = Math.min(innerBottom, separatorY + 1);
            int embBottom = innerBottom;

            // --- Draw finalized history bars ---
            if (history != null) {
                g2d.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.7f));
                for (LLMActivityEntry entry : history) {
                    if (entry.endTimestampMs() < now - WINDOW_MS) {
                        continue; // clipped off the left edge
                    }
                    int x1 = mapTimeToX(entry.startTimestampMs(), now, innerLeft, graphWidth);
                    int x2 = mapTimeToX(entry.endTimestampMs(), now, innerLeft, graphWidth);
                    x1 = clamp(x1, innerLeft, innerRight);
                    x2 = clamp(x2, innerLeft, innerRight);
                    int barWidth = x2 - x1;
                    if (barWidth <= 0) {
                        continue;
                    }
                    int[] band = bandFor(entry.phase(), llmTop, llmBottom, embTop, embBottom);
                    if (band == null) {
                        continue;
                    }
                    g2d.setColor(colorFor(entry.phase()));
                    g2d.fillRect(x1, band[0], barWidth, band[1] - band[0]);
                }

                // --- Draw the in-progress phase (with a border outline) ---
                if (currentPhase != LLMActivityPhase.Idle && phaseStartMs > 0) {
                    int x1 = mapTimeToX(phaseStartMs, now, innerLeft, graphWidth);
                    int x2 = mapTimeToX(now, now, innerLeft, graphWidth);
                    x1 = clamp(x1, innerLeft, innerRight);
                    x2 = clamp(x2, innerLeft, innerRight);
                    int barWidth = x2 - x1;
                    int[] band = bandFor(currentPhase, llmTop, llmBottom, embTop, embBottom);
                    if (band != null && barWidth > 0) {
                        g2d.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.7f));
                        g2d.setColor(colorFor(currentPhase));
                        g2d.fillRect(x1, band[0], barWidth, band[1] - band[0]);

                        // Outline the active bar at full alpha.
                        g2d.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
                        g2d.setColor(ThemeUtils.getNodeBorderColor(currentPhase.getHue()));
                        g2d.setStroke(new BasicStroke(1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        g2d.drawRect(x1, band[0], barWidth, band[1] - band[0] - 1);
                    }
                }
            }

            // --- Separator line between the two rows ---
            g2d.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
            g2d.setColor(lineColor);
            g2d.setStroke(new BasicStroke(1f));
            g2d.drawLine(innerLeft, separatorY, innerRight, separatorY);

            // --- Left-aligned text (latest status line + feature badges) ---
            List<AcpSessionActivity> acpActivity = readAcpActivity();
            paintText(history, currentPhase, currentTokens, phaseStartMs, now, acpActivity, g2d, width);

            if (showLegend) {
                paintLegend(g2d, width, height);
            }

        } finally {
            g2d.dispose();
        }
    }

    /**
     * Draws the two left-aligned status lines, mirroring the memory graph's
     * {@code paintText}: {@code x=TEXT_X}, baselines measured from the font metrics,
     * color {@code getTextForeground()}, font {@code Font.DIALOG}.
     *
     * <p>Line 1 is the latest status across features, selected by
     * {@link #latestStatusLine(List)} from the LLM tracker's current phase (the
     * existing phase format: the short label, plus tok/s or, for ToolCall
     * phases, the elapsed time) and the ACP session states. Line 2 is the row
     * of feature badges (LLM, MCP, ACP) in fixed order, each a measured chip
     * (see {@link #paintBadges}); chips that do not apply render nothing.</p>
     */
    private void paintText(List<LLMActivityEntry> history,
                           LLMActivityPhase currentPhase,
                           int currentTokens,
                           long phaseStartMs,
                           long now,
                           List<AcpSessionActivity> acpActivity,
                           Graphics2D g2d,
                           int width) {
        g2d.setFont(infoFont);
        FontMetrics fontMetrics = g2d.getFontMetrics(infoFont);
        g2d.setColor(ThemeUtils.getCurrentStyle().getTextForeground());

        int maxWidth = width - TEXT_X - PADDING;

        String aiText = latestStatusLine(statusCandidates(currentPhase, phaseStartMs, now,
                currentTokens, history, acpActivity));

        int line1Baseline = PADDING + fontMetrics.getAscent();
        int line2Baseline = PADDING + fontMetrics.getHeight() + TEXT_LINE_GAP + fontMetrics.getAscent();

        g2d.drawString(ellipsize(aiText, fontMetrics, maxWidth), TEXT_X, line1Baseline);
        paintBadges(g2d, fontMetrics, currentPhase, acpActivity, line2Baseline, width);
    }

    /**
     * The status-line candidates from the LLM tracker's current phase. Only a
     * non-idle phase contributes: the phase just finished (tracker back to
     * Idle) is not an ACP/tracker status, and the finalized timeline bars
     * still show it. The text is the existing overlay phase format.
     */
    private static List<StatusCandidate> statusCandidates(LLMActivityPhase currentPhase,
                                                          long phaseStartMs,
                                                          long now,
                                                          int currentTokens,
                                                          List<LLMActivityEntry> history,
                                                          List<AcpSessionActivity> acpActivity) {
        List<StatusCandidate> candidates = new ArrayList<>();
        if (currentPhase != LLMActivityPhase.Idle) {
            candidates.add(new StatusCandidate(true, phaseStartMs, phaseText(currentPhase, phaseStartMs, now, currentTokens, history)));
        }
        if (acpActivity != null) {
            for (AcpSessionActivity activity : acpActivity) {
                if (activity == null || activity.state() == null) {
                    continue;
                }
                candidates.add(new StatusCandidate(
                        activity.state() != AcpSessionActivityState.IDLE,
                        activity.lastActivityMs(),
                        acpText(activity)));
            }
        }
        return candidates;
    }

    /** The tracker's phase text in the existing overlay format. */
    private static String phaseText(LLMActivityPhase currentPhase,
                                    long phaseStartMs,
                                    long now,
                                    int currentTokens,
                                    List<LLMActivityEntry> history) {
        int tokensPerSec = currentTokens;
        if ((tokensPerSec == 0) && history != null && !history.isEmpty()) {
            LLMActivityEntry last = history.get(history.size() - 1);
            if (last.tokenCount() > 0) {
                tokensPerSec = last.tokenCount();
            }
        }
        if (currentPhase == LLMActivityPhase.ToolCall && phaseStartMs > 0) {
            // MCP operations are ToolCall phases without a token flow (tokenCount = 0):
            // a tok/s figure would be zero or would leak the previous phase's tokens, so
            // the elapsed time is shown instead.
            return "AI: " + currentPhase.getShortLabel() + " " + formatElapsed(now - phaseStartMs);
        }
        String text = "AI: " + currentPhase.getShortLabel();
        if (tokensPerSec > 0) {
            text += " " + tokensPerSec + " tok/s";
        }
        return text;
    }

    /**
     * The ACP overlay line for one open session record. Package-private: the
     * state-to-wording contract is pinned by the selector test. An expression
     * switch (no {@code default}): the enum's four states each name their own
     * line, so a newly added state is a compile error rather than a silent
     * "working".
     */
    static String acpText(AcpSessionActivity activity) {
        String agent = activity.agentName() != null && !activity.agentName().isBlank()
                ? activity.agentName() : "agent";
        // The tool name (when the record carries one) names what the agent is
        // currently running.
        String working = activity.toolName() != null && !activity.toolName().isBlank()
                ? "ACP " + agent + ": working: " + activity.toolName()
                : "ACP " + agent + ": working";
        return switch (activity.state()) {
            case WORKING -> working;
            case AWAITING_PERMISSION -> "ACP " + agent + ": awaiting your answer";
            case OPENING -> "ACP " + agent + ": working";
            case IDLE -> "ACP " + agent + ": idle";
        };
    }

    /**
     * Queries the ACP activity supplier on the EDT (paint time), null-safe:
     * no supplier or a null result means no ACP data.
     */
    private List<AcpSessionActivity> readAcpActivity() {
        Supplier<List<AcpSessionActivity>> supplier = acpActivitySupplier;
        if (supplier == null) {
            return null;
        }
        return supplier.get();
    }

    /**
     * The badge row (line 2): the feature chips in fixed order LLM, MCP, ACP.
     * Chip width = measured label width plus the horizontal padding, chip
     * height = font height plus the vertical padding (all measured, the gaps
     * pure). Chips that do not apply render nothing. Active features (the
     * matching tracker phase, an ACP session not idle) get the theme's
     * primary fill; plain ones a muted outline.
     */
    private void paintBadges(Graphics2D g2d,
                             FontMetrics fontMetrics,
                             LLMActivityPhase currentPhase,
                             List<AcpSessionActivity> acpActivity,
                             int baseline,
                             int width) {
        JIPipeDesktopModernThemeStyle theme = ThemeUtils.getCurrentStyle();
        int chipHeight = fontMetrics.getHeight() + 2 * CHIP_V_PADDING;
        int chipY = baseline - fontMetrics.getAscent() - CHIP_V_PADDING;

        MicroserviceState embeddingState = null;
        JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
        if (aiService != null) {
            embeddingState = aiService.getEmbeddingModelStatus();
        }
        List<BadgeChip> chips = assembleBadges(
                embeddingState,
                JIPipeDesktopMCPIntegration.currentLayerState(),
                acpClientAvailable(),
                currentPhase == LLMActivityPhase.Embedding,
                currentPhase == LLMActivityPhase.ToolCall,
                acpActivity);

        int x = TEXT_X;
        for (BadgeChip chip : chips) {
            int chipWidth = fontMetrics.stringWidth(chip.label()) + 2 * CHIP_H_PADDING;
            if (x + chipWidth > width - PADDING) {
                break; // the row ran out of space: omit the remaining chips
            }
            int arc = Math.min(CHIP_ARC, chipHeight);
            if (chip.active()) {
                g2d.setColor(theme.getPrimaryColor());
                g2d.fillRoundRect(x, chipY, chipWidth, chipHeight, arc, arc);
                g2d.setColor(theme.getTextForeground());
            } else {
                g2d.setColor(theme.getTextMuted());
                g2d.drawRoundRect(x, chipY, chipWidth, chipHeight, arc, arc);
                g2d.setColor(theme.getTextMuted());
            }
            g2d.drawString(chip.label(), x + CHIP_H_PADDING, baseline);
            x += chipWidth + CHIP_H_PADDING;
        }
    }

    /**
     * One badge chip: its measured label and its OWN active flag. The flag
     * travels with the chip (never is derived from the chip's position in
     * the row): when an earlier chip is omitted, the flags of the later
     * chips must not shift (that shift was the bug the active highlight
     * vanished with).
     */
    record BadgeChip(String label, boolean active) {
    }

    /**
     * Assembles the badge chips in fixed order LLM, MCP, ACP: which chips
     * exist and whether each is active. The active flag belongs to the
     * feature the chip represents, independent of which other chips are
     * shown. Headless and pure (enums, booleans, the activity record list
     * in), so the shown/active predicates are testable without a component.
     *
     * @param embeddingState   the LLM embedding model's state, or null when
     *                         there is no AI service component (no LLM chip)
     * @param mcpState         the MCP layer's state (no MCP chip when Off)
     * @param acpClientAvailable the ACP client capability's AVAILABLE state
     *                         (no ACP chip when false)
     * @param llmActive        the LLM chip's active flag (the embedding phase
     *                         is the current tracker phase)
     * @param mcpActive        the MCP chip's active flag (the tool-call phase
     *                         is the current tracker phase)
     * @param acpActivities    the ACP activity snapshot (any session not idle
     *                         makes the ACP chip active), or null for none
     * @return the chips to render, in order (possibly empty)
     */
    static List<BadgeChip> assembleBadges(MicroserviceState embeddingState,
                                          JIPipeDesktopMCPIntegration.LayerState mcpState,
                                          boolean acpClientAvailable,
                                          boolean llmActive,
                                          boolean mcpActive,
                                          List<AcpSessionActivity> acpActivities) {
        List<BadgeChip> chips = new ArrayList<>(3);
        if (embeddingState == MicroserviceState.Ready || embeddingState == MicroserviceState.Starting) {
            chips.add(new BadgeChip("LLM", llmActive));
        }
        if (mcpState != JIPipeDesktopMCPIntegration.LayerState.Off) {
            chips.add(new BadgeChip("MCP", mcpActive));
        }
        if (acpClientAvailable) {
            boolean acpActive = false;
            if (acpActivities != null) {
                for (AcpSessionActivity activity : acpActivities) {
                    if (activity != null && activity.state() != null && activity.state() != AcpSessionActivityState.IDLE) {
                        acpActive = true;
                        break;
                    }
                }
            }
            chips.add(new BadgeChip("ACP", acpActive));
        }
        return chips;
    }

    /** Whether the ACP client capability resolves AVAILABLE (the ACP badge's shown state). */
    private static boolean acpClientAvailable() {
        try {
            JIPipeCapabilityStatus status = JIPipe.getCapabilities().getStatus("ai:acp-client");
            return status != null && status.state() == JIPipeCapabilityStatus.State.AVAILABLE;
        } catch (RuntimeException e) {
            return false; // fail closed: a broken capability read is "no ACP"
        }
    }

    /**
     * Formats an elapsed phase duration for the overlay line: seconds with one decimal
     * below a minute, minutes and seconds above. Locale-neutral (the default locale's
     * decimal separator would vary the rendered width).
     */
    private static String formatElapsed(long ms) {
        long totalSeconds = Math.max(0, ms) / 1000;
        if (totalSeconds < 60) {
            return String.format(Locale.ROOT, "%.1fs", Math.max(0, ms) / 1000.0);
        }
        return (totalSeconds / 60) + "m " + String.format(Locale.ROOT, "%02ds", totalSeconds % 60);
    }

    /**
     * Ellipsizes a text to the given pixel width with a trailing "..." (measured, never
     * assumed). Returns an empty string when not even the ellipsis fits.
     */
    private String ellipsize(String text, FontMetrics fontMetrics, int maxWidth) {
        if (text == null) {
            return "";
        }
        if (fontMetrics.stringWidth(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "...";
        if (fontMetrics.stringWidth(ellipsis) > maxWidth) {
            return "";
        }
        int lo = 0;
        int hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (fontMetrics.stringWidth(text.substring(0, mid) + ellipsis) <= maxWidth) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return text.substring(0, lo) + ellipsis;
    }

    /**
     * Maps a wall-clock timestamp to an x coordinate within the visible window.
     *
     * @param t          the timestamp (ms)
     * @param now        current time (right edge)
     * @param innerLeft  left x of the inner area
     * @param graphWidth pixel width of the inner area
     * @return the x coordinate (not clamped)
     */
    private int mapTimeToX(long t, long now, int innerLeft, double graphWidth) {
        double frac = (double) (t - (now - WINDOW_MS)) / (double) WINDOW_MS;
        return innerLeft + (int) Math.round(frac * graphWidth);
    }

    /**
     * Selects the vertical band (top/bottom y) for a phase's row.
     *
     * @param phase     the phase
     * @param llmTop    top y of the LLM row
     * @param llmBottom bottom y of the LLM row
     * @param embTop    top y of the embedding row
     * @param embBottom bottom y of the embedding row
     * @return {@code {topY, bottomY}} or null if the phase maps to no row
     */
    private int[] bandFor(LLMActivityPhase phase, int llmTop, int llmBottom, int embTop, int embBottom) {
        if (phase == LLMActivityPhase.Embedding) {
            return new int[]{embTop, embBottom};
        } else if (phase == LLMActivityPhase.Thinking
                || phase == LLMActivityPhase.Response
                || phase == LLMActivityPhase.ToolCall) {
            return new int[]{llmTop, llmBottom};
        }
        return null;
    }

    /**
     * Theme-derived color for a phase. Idle uses {@code getTextMuted()} (the hue
     * API returns the panel background for the {@code -1} hue, which is not
     * useful as a busy bar color).
     */
    private Color colorFor(LLMActivityPhase phase) {
        if (phase == LLMActivityPhase.Idle || phase.getHue() < 0) {
            return idleColor;
        }
        return ThemeUtils.getNodeFillColor(phase.getHue());
    }

    private void paintLegend(Graphics2D g2d, int width, int height) {
        LLMActivityPhase[] phases = {
                LLMActivityPhase.Thinking,
                LLMActivityPhase.Response,
                LLMActivityPhase.ToolCall,
                LLMActivityPhase.Embedding,
                LLMActivityPhase.Idle
        };
        String[] labels = {"Thinking", "Response", "Tool call", "Embedding", "Idle"};

        g2d.setFont(infoFont);
        FontMetrics fm = g2d.getFontMetrics(infoFont);

        int swatchSize = 8;
        int swatchGap = 4;
        int lineGap = 2;
        int padding = 6;

        int rowHeight = Math.max(swatchSize, fm.getHeight()) + lineGap;
        int legendWidth = 0;
        for (String label : labels) {
            int w = swatchSize + swatchGap + fm.stringWidth(label);
            legendWidth = Math.max(legendWidth, w);
        }
        legendWidth += padding * 2;
        int legendHeight = rowHeight * labels.length - lineGap + padding * 2;

        int legendX = 4;
        int legendY = height - legendHeight - 4;

        g2d.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.85f));
        g2d.setColor(ThemeUtils.getCurrentStyle().getWindowBackground());
        g2d.fillRoundRect(legendX, legendY, legendWidth, legendHeight, 6, 6);
        g2d.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
        g2d.setColor(ThemeUtils.getCurrentStyle().getBorderColor());
        g2d.setStroke(new BasicStroke(1f));
        g2d.drawRoundRect(legendX, legendY, legendWidth, legendHeight, 6, 6);

        for (int i = 0; i < phases.length; i++) {
            int rowY = legendY + padding + i * rowHeight;
            int swatchX = legendX + padding;
            int textX = swatchX + swatchSize + swatchGap;

            g2d.setColor(colorFor(phases[i]));
            g2d.fillRect(swatchX, rowY + (fm.getHeight() - swatchSize) / 2, swatchSize, swatchSize);
            g2d.setColor(ThemeUtils.getCurrentStyle().getBorderColor());
            g2d.drawRect(swatchX, rowY + (fm.getHeight() - swatchSize) / 2, swatchSize, swatchSize);

            g2d.setColor(ThemeUtils.getCurrentStyle().getTextForeground());
            g2d.drawString(labels[i], textX, rowY + fm.getAscent());
        }
    }
}
