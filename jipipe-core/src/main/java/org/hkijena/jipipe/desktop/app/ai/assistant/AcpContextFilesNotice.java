package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.hkijena.jipipe.api.acp.AcpAgentConventions;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;

/**
 * The UI-only notice that a fresh AI session shows after the prompt guidance:
 * it explains which context files JIPipe created in the session's working
 * directory for the agent, and that the agent needs them.
 * <p>
 * The text is composed from the agent's own {@link AcpAgentConventions}, so a
 * session is only told about the files ITS agent reads (an opencode session
 * never mentions CLAUDE.md). The provisioner writes the instruction file and
 * a fixed set of skills into the context directory on session start, so the
 * notice states the fact with the convention's file name and skill root and
 * the skill count.
 * <p>
 * Headless by design: no Swing, no JIPipe instance. The panel decides
 * rendering; this class only supplies the text and the show condition.
 */
public final class AcpContextFilesNotice {

    private AcpContextFilesNotice() {
    }

    /**
     * Composes the notice text for the given conventions.
     *
     * @param conventions the agent's own context conventions, must not be
     *                    null
     * @param skillCount  the number of skills provisioned into the skill root
     * @return the notice text, plain hyphens only
     */
    public static String text(AcpAgentConventions conventions, int skillCount) {
        String count = countInWords(skillCount);
        return "JIPipe created " + conventions.instructionFile() + " and " + count
                + " JIPipe skills in " + conventions.skillRoot() + "/ for this session. "
                + "The agent needs these files to work with your project.";
    }

    /**
     * Whether the notice should show for the record: exactly the guidance
     * condition the panel already uses for its "You can now type..." entry,
     * i.e. the record's transcript is null or empty. A persisted entry (an
     * agent NOTICE or the session manager's error from a failed open) means
     * the session has content, so the "files were created" claim is skipped.
     *
     * @param record the record, may be null
     * @return true when the transcript is null or empty
     */
    public static boolean shouldShow(AcpSessionRecord record) {
        return record != null
                && (record.getTranscript() == null || record.getTranscript().isEmpty());
    }

    /**
     * Renders a small count in words where natural (0-10), else the digit.
     *
     * @param count the count
     * @return the spelled-out word for 0-10, else the decimal form
     */
    private static String countInWords(int count) {
        switch (count) {
            case 0:
                return "zero";
            case 1:
                return "one";
            case 2:
                return "two";
            case 3:
                return "three";
            case 4:
                return "four";
            case 5:
                return "five";
            case 6:
                return "six";
            case 7:
                return "seven";
            case 8:
                return "eight";
            case 9:
                return "nine";
            case 10:
                return "ten";
            default:
                return Integer.toString(count);
        }
    }
}
