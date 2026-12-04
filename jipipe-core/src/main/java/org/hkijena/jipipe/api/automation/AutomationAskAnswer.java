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

package org.hkijena.jipipe.api.automation;

/**
 * The answer to one "ask before running" prompt, carried end to end from the
 * presentation (the status bar ask balloon) back through the endpoint into the
 * response envelope. It is a small tri-state:
 * <ul>
 * <li>{@link #approved(String)}: the user allowed the operation; an optional
 * free-text {@code note} may travel with it (see {@link #getNote()}).</li>
 * <li>{@link #denied(String)}: the user refused the operation.</li>
 * <li>{@link #afk()}: the user was not present, so the wait ran out without a
 * decision (the endpoint maps this to its distinct {@code afk} envelope code
 * instead of a plain {@code denied}).</li>
 * </ul>
 * The note is the user's optional message for the agent (for example "please use
 * the red channel"). Blank notes are normalized to {@code null}, so
 * {@code approved("  ")} carries no note, exactly like {@code approved(null)}.
 * <p>
 * The answer is immutable and thread-safe: the presentation sets it once (the
 * first answer wins, see
 * {@code JIPipeDesktopMCPIntegration.PendingAsk}), and the waiting endpoint
 * thread reads it after the ask bound. It deliberately carries NO grant-always
 * dimension: "allow always (this project)" is a separate writeback the desktop
 * integration performs from its own answer flow, not part of the carrier.
 */
public final class AutomationAskAnswer {

    private final boolean approved;
    private final String note;
    private final boolean afk;

    private AutomationAskAnswer(boolean approved, String note, boolean afk) {
        this.approved = approved;
        this.note = note;
        this.afk = afk;
    }

    /**
     * An approved answer, with an optional free-text note for the agent.
     *
     * @param note the note, or null/blank for none (blank is normalized to null)
     */
    public static AutomationAskAnswer approved(String note) {
        return new AutomationAskAnswer(true, normalize(note), false);
    }

    /**
     * A denied answer, with an optional free-text note for the agent.
     *
     * @param note the note, or null/blank for none (blank is normalized to null)
     */
    public static AutomationAskAnswer denied(String note) {
        return new AutomationAskAnswer(false, normalize(note), false);
    }

    /**
     * The "user is afk" answer: the ask wait ran out (or the waiting thread was
     * interrupted) without a decision. The endpoint maps this to its distinct
     * {@code afk} envelope code, and the broker renders it as the
     * retry-later message instead of a denial.
     */
    public static AutomationAskAnswer afk() {
        return new AutomationAskAnswer(false, null, true);
    }

    /**
     * @return true when the user approved the operation
     */
    public boolean isApproved() {
        return approved;
    }

    /**
     * The user's optional note for the agent, or null when none was given (or
     * the note was blank).
     */
    public String getNote() {
        return note;
    }

    /**
     * @return true when this is the "user is afk" outcome (no decision within the ask bound)
     */
    public boolean isAfk() {
        return afk;
    }

    private static String normalize(String note) {
        if (note == null) {
            return null;
        }
        String trimmed = note.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Override
    public String toString() {
        if (afk) {
            return "AutomationAskAnswer[afk]";
        }
        return "AutomationAskAnswer[" + (approved ? "approved" : "denied")
                + (note != null ? ", note='" + note + "'" : "") + "]";
    }
}
