package org.hkijena.jipipe.api.acp;

/**
 * The kind of a {@link AcpTranscriptEntry}, normalized across agents. This is
 * JIPipe's own render model, independent of any agent's ACP
 * {@code session/update} variant names: the session manager maps the agent's
 * updates onto these, and the AI panel renders them.
 * <p>
 * The serialized name of each constant is its identifier (the default enum
 * behaviour), which is persisted in saved projects: keep the constants stable.
 */
public enum AcpTranscriptEntryType {
    /** A message the user sent to the agent. */
    USER_MESSAGE,
    /** A message chunk the agent sent. */
    AGENT_MESSAGE,
    /** A thought / reasoning chunk the agent sent. */
    AGENT_THOUGHT,
    /** A tool call the agent announced. */
    TOOL_CALL,
    /** An update to an ongoing tool call (status, content). */
    TOOL_CALL_UPDATE,
    /** A plan the agent published. */
    PLAN,
    /** A notice for inline rendering. */
    NOTICE,
    /** A usage / cost update for the session header. */
    USAGE,
    /** A compaction of the earlier conversation. */
    COMPACTION,
    /**
     * One MCP operation dispatch attempt, appended by the MCP integration
     * (not by the agent): the tool name carries the operation id, the text
     * the outcome line (e.g. {@code ok (120 ms)} or {@code refused: ...}).
     */
    MCP_CALL
}
