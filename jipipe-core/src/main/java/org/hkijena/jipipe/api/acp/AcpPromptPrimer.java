package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;

import java.util.List;

/**
 * Prepends the restore context of a previous session to the first prompt of a
 * re-opened one. The session manager (task 7) obtains a primer from
 * {@link AcpTranscriptRestore#primer} and applies it to the list of content
 * blocks that make up the first {@code session/prompt}: the primer's block(s)
 * go at the front, ahead of the user's new message.
 * <p>
 * A primer is a small stateful value (it captured the record and the rung at
 * construction). Applying it twice, or to several prompt lists, prepends the
 * same block(s) each time.
 */
public interface AcpPromptPrimer {
    /**
     * Prepends this primer's content block(s) to the given prompt block list.
     *
     * @param out the prompt's content blocks, mutated in place
     */
    void apply(List<AcpSchema.ContentBlock> out);
}
