package org.hkijena.jipipe.desktop.app.ai.assistant;

/**
 * The document type an AI session transcript can be exported as. The owning
 * panel's export entry point takes one of these; the save dialog and the
 * rendered file name derive the target from the format's file extension.
 */
public enum AcpTranscriptExportFormat {
    JSON,
    MARKDOWN;

    /**
     * @return the file name extension of this format, including the leading
     *         dot ({@code .json} / {@code .md})
     */
    public String extension() {
        return this == JSON ? ".json" : ".md";
    }

    /**
     * @return true when this is the JSON document, false for Markdown
     */
    public boolean asJson() {
        return this == JSON;
    }
}
