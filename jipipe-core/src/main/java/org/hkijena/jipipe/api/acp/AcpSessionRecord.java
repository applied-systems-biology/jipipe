package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;

import java.util.ArrayList;
import java.util.List;

/**
 * A JIPipe-owned record of one AI session: which agent launched it, where it
 * worked, and the normalized {@link AcpTranscriptEntry transcript}. This is
 * the persistence-facing model: it is serialized with JIPipe's Jackson 2
 * stack into the project's {@code ai-sessions} part (task 8), so the field
 * names and the enum constant names are the persisted contract and must stay
 * stable across agents and machines.
 * <p>
 * The {@code id} is JIPipe's own stable session identifier. The
 * {@code agentSideSessionId} and {@code cwd} are machine-specific hints used
 * by the restore ladder, never contract: they are allowed to be stale or
 * absent on a reopened project. The timestamps are dumb fields; the session
 * manager (task 7) owns when they change.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AcpSessionRecord {
    private String id;
    private String title;
    private String launchConfigId;
    private String agentSideSessionId;
    /**
     * The session's working directory: the <b>project folder</b> (the
     * user-visible work directory holding the project file and the user's
     * data), resolved at creation time via
     * {@link AcpAgentContextDirectories#contextDirectory}. NEVER the JIPX
     * workspace folder (internal data inside the project's temporary
     * directory - an agent rooted there cannot see any user files). A record
     * keeps the cwd it was created with; it is the directory "Open session
     * folder" navigates to.
     */
    private String cwd;
    /**
     * Extra directories the session's sandbox can reach beyond the cwd: the
     * project's <b>user paths</b> (project settings) as absolute paths,
     * filled at creation time via
     * {@link AcpAgentContextDirectories#userPathDirectories}. Users steer
     * workflows to those linked dataset folders, so the agent must be able
     * to read them; the provisioned instruction block names them (see
     * {@link AcpAgentContextProvisioner}).
     */
    private List<String> additionalDirectories = new ArrayList<>();
    private String modeId;
    private long createdAtEpochMs;
    private long updatedAtEpochMs;
    private List<AcpTranscriptEntry> transcript = new ArrayList<>();

    /**
     * Creates an empty record for Jackson deserialization: every field is set
     * by the setters afterwards. The list fields are already empty.
     */
    public AcpSessionRecord() {
    }

    /**
     * Creates a record from every field. Null {@code additionalDirectories}
     * and {@code transcript} are normalized to empty lists.
     *
     * @param id                    JIPipe's stable session id
     * @param title                 the session title
     * @param launchConfigId        the launch config id of the agent that ran it
     * @param agentSideSessionId    the agent's own session id, if known
     * @param cwd                   the working directory the session ran in
     * @param additionalDirectories extra directories the session could reach
     * @param modeId                the session mode id, if the agent offers modes
     * @param createdAtEpochMs      creation time, epoch milliseconds
     * @param updatedAtEpochMs      last-update time, epoch milliseconds
     * @param transcript            the normalized transcript, may be empty
     */
    public AcpSessionRecord(String id, String title, String launchConfigId, String agentSideSessionId,
                            String cwd, List<String> additionalDirectories, String modeId,
                            long createdAtEpochMs, long updatedAtEpochMs,
                            List<AcpTranscriptEntry> transcript) {
        this.id = id;
        this.title = title;
        this.launchConfigId = launchConfigId;
        this.agentSideSessionId = agentSideSessionId;
        this.cwd = cwd;
        this.additionalDirectories = additionalDirectories == null ? new ArrayList<>() : new ArrayList<>(additionalDirectories);
        this.modeId = modeId;
        this.createdAtEpochMs = createdAtEpochMs;
        this.updatedAtEpochMs = updatedAtEpochMs;
        this.transcript = transcript == null ? new ArrayList<>() : new ArrayList<>(transcript);
    }

    /**
     * Creates a new, empty record with both timestamps set to now, no
     * agent-side session id, no mode, and no transcript. The session manager
     * fills in the cwd-dependent and agent-dependent fields afterwards.
     *
     * @param id             JIPipe's stable session id
     * @param title          the session title
     * @param launchConfigId the launch config id of the agent
     * @param cwd            the working directory the session will run in
     * @return the new record
     */
    public static AcpSessionRecord create(String id, String title, String launchConfigId, String cwd) {
        long now = System.currentTimeMillis();
        return new AcpSessionRecord(id, title, launchConfigId, null, cwd, new ArrayList<>(), null, now, now, new ArrayList<>());
    }

    @JsonGetter("id")
    public String getId() {
        return id;
    }

    @JsonSetter("id")
    public void setId(String id) {
        this.id = id;
    }

    @JsonGetter("title")
    public String getTitle() {
        return title;
    }

    @JsonSetter("title")
    public void setTitle(String title) {
        this.title = title;
    }

    @JsonGetter("launchConfigId")
    public String getLaunchConfigId() {
        return launchConfigId;
    }

    @JsonSetter("launchConfigId")
    public void setLaunchConfigId(String launchConfigId) {
        this.launchConfigId = launchConfigId;
    }

    @JsonGetter("agentSideSessionId")
    public String getAgentSideSessionId() {
        return agentSideSessionId;
    }

    @JsonSetter("agentSideSessionId")
    public void setAgentSideSessionId(String agentSideSessionId) {
        this.agentSideSessionId = agentSideSessionId;
    }

    @JsonGetter("cwd")
    public String getCwd() {
        return cwd;
    }

    @JsonSetter("cwd")
    public void setCwd(String cwd) {
        this.cwd = cwd;
    }

    @JsonGetter("additionalDirectories")
    public List<String> getAdditionalDirectories() {
        return additionalDirectories;
    }

    @JsonSetter("additionalDirectories")
    public void setAdditionalDirectories(List<String> additionalDirectories) {
        this.additionalDirectories = additionalDirectories == null ? new ArrayList<>() : new ArrayList<>(additionalDirectories);
    }

    @JsonGetter("modeId")
    public String getModeId() {
        return modeId;
    }

    @JsonSetter("modeId")
    public void setModeId(String modeId) {
        this.modeId = modeId;
    }

    @JsonGetter("createdAtEpochMs")
    public long getCreatedAtEpochMs() {
        return createdAtEpochMs;
    }

    @JsonSetter("createdAtEpochMs")
    public void setCreatedAtEpochMs(long createdAtEpochMs) {
        this.createdAtEpochMs = createdAtEpochMs;
    }

    @JsonGetter("updatedAtEpochMs")
    public long getUpdatedAtEpochMs() {
        return updatedAtEpochMs;
    }

    @JsonSetter("updatedAtEpochMs")
    public void setUpdatedAtEpochMs(long updatedAtEpochMs) {
        this.updatedAtEpochMs = updatedAtEpochMs;
    }

    @JsonGetter("transcript")
    public List<AcpTranscriptEntry> getTranscript() {
        return transcript;
    }

    /**
     * Derives a session title from the first user prompt: the first non-blank
     * line, whitespace-collapsed, truncated to 48 characters (an ellipsis is
     * appended when cut). Null or blank prompts yield null (the caller keeps
     * the current title).
     *
     * @param prompt the user's prompt text, may be null
     * @return the derived title, or null
     */
    public static String deriveTitle(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return null;
        }
        String firstLine = null;
        for (String line : prompt.split("\n", -1)) {
            if (!line.isBlank()) {
                firstLine = line;
                break;
            }
        }
        if (firstLine == null) {
            return null;
        }
        String collapsed = firstLine.strip().replaceAll("\\s+", " ");
        if (collapsed.isEmpty()) {
            return null;
        }
        if (collapsed.length() <= 48) {
            return collapsed;
        }
        return collapsed.substring(0, 48) + "\u2026";
    }

    @JsonSetter("transcript")
    public void setTranscript(List<AcpTranscriptEntry> transcript) {
        this.transcript = transcript == null ? new ArrayList<>() : new ArrayList<>(transcript);
    }
}
