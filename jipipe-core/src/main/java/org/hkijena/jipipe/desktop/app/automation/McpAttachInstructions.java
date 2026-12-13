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

package org.hkijena.jipipe.desktop.app.automation;

import org.hkijena.jipipe.api.acp.AcpMcpPromptGenerator;
import org.hkijena.jipipe.api.servers.SharedServerDiscoveryFile;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;
import org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * The "attach an agent to JIPipe's MCP server" instructions system (#1492): ONE
 * implementation shared by the surfaces that offer it - the AI setup page's MCP card
 * and the AI monitor's MCP page - so both copy the same combined prompt built from
 * the same current settings.
 * <p>
 * The prompt is the COMBINED attach prompt ({@link AcpMcpPromptGenerator#combined}:
 * streamable HTTP preferred, the stdio proxy fallback; the agent picks the transport
 * its client supports). Values are never invented: the endpoint URL prefers the ACTUAL
 * broker port from a fresh discovery file (the configured port may have fallen back to
 * a free one when 8781 was occupied), and the bearer token is only named when
 * require-token is on and the shared token file exists (the stdio option references
 * the token by its FILE path, so the raw token appears only in the HTTP option).
 * <p>
 * {@link #copyWithPreview(Component, String)} copies the prompt and shows the preview
 * dialog (the copied text is rendered readonly, so the user can also copy it from
 * there or paste it elsewhere).
 */
public final class McpAttachInstructions {

    private McpAttachInstructions() {
    }

    /**
     * Builds the combined attach prompt from the CURRENT MCP settings (the endpoint URL,
     * the stdio proxy launch command, and the token information). Throws a
     * {@link RuntimeException} when a settings or file read fails: callers decide how to
     * surface that (the setup card shows an error dialog and leaves the clipboard alone).
     *
     * @return the prompt text
     */
    public static String combinedPrompt() {
        String url = endpointUrl();
        return AcpMcpPromptGenerator.combined(url,
                MCPStdioProxyMain.buildLaunchCommand(url),
                tokenOrNull(), tokenFilePathOrNull());
    }

    /**
     * Copies the given prompt to the clipboard and shows the preview dialog: the copied
     * text is rendered readonly below a confirmation line.
     *
     * @param parent the parent component for the dialog
     * @param prompt the prompt text (already built; copied verbatim)
     */
    public static void copyWithPreview(Component parent, String prompt) {
        UIUtils.copyToClipboard(prompt);
        JIPipeDesktopDialogs.builder(SwingUtilities.getWindowAncestor(parent), "Copy instructions for agent")
                .content(UIUtils.boxVertical(new JLabel("The following instructions have been copied:"),
                        UIUtils.setMinSize(new JScrollPane(UIUtils.createReadonlyTextArea(prompt)), 128, 256),
                        new JLabel("Paste them into your agent. It will take care of binding against JIPipe.")))
                .size(640, 480)
                .show();
    }

    /**
     * The local MCP endpoint URL. Prefers the ACTUAL broker port from the discovery file
     * (the configured port may have fallen back to a free one when 8781 was occupied);
     * the discovery file carries the real port and is written when the broker starts and
     * deleted when it stops, so a fresh file (live PID) is trusted. When the file is
     * absent or stale (broker not running / PID gone), falls back to the configured port.
     */
    public static String endpointUrl() {
        int port = liveBrokerPortOrConfigured();
        return "http://127.0.0.1:" + port + "/mcp";
    }

    /**
     * The broker's actual port from a fresh discovery file (live PID), else the configured
     * port. Reuses {@link SharedServerDiscoveryFile} for the read (no hand-rolled JSON).
     */
    private static int liveBrokerPortOrConfigured() {
        MCPApplicationSettings settings = MCPApplicationSettings.getInstance();
        int configured = settings != null ? settings.getPort() : 8781;
        try {
            // Same path the broker client uses: <userDir>/mcp/discovery.json.
            java.nio.file.Path discovery = PathUtils.getJIPipeUserDir()
                    .resolve("mcp").resolve("discovery.json");
            SharedServerDiscoveryFile.DiscoveryData data = SharedServerDiscoveryFile.read(discovery);
            if (data != null && data.getPort() > 0
                    && SharedServerDiscoveryFile.isPidAlive(data.getPid())) {
                return data.getPort();
            }
        } catch (RuntimeException e) {
            // A failed discovery read is not fatal: fall back to the configured
            // port (the common case when the broker is not running at all).
        }
        return configured;
    }

    /** The shared token file path ({@code <JIPipe user dir>/mcp/token}). */
    private static java.nio.file.Path tokenFile() {
        return PathUtils.getJIPipeUserDir().resolve("mcp").resolve("token");
    }

    /**
     * The bearer token as a string, or null: only when require-token is on AND
     * the token file exists (never invented).
     */
    private static String tokenOrNull() {
        String path = tokenFilePathOrNull();
        if (path == null) {
            return null;
        }
        try {
            String token = java.nio.file.Files.readString(java.nio.file.Path.of(path)).trim();
            return token.isEmpty() ? null : token;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /**
     * The token file path to offer, or null: only when require-token is on AND
     * the token file exists.
     */
    private static String tokenFilePathOrNull() {
        MCPApplicationSettings settings = MCPApplicationSettings.getInstance();
        if (settings != null && settings.isRequireToken()) {
            java.nio.file.Path file = tokenFile();
            if (java.nio.file.Files.isRegularFile(file)) {
                return file.toString();
            }
        }
        return null;
    }
}
