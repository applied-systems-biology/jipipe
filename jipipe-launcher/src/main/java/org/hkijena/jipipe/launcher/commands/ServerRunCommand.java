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

package org.hkijena.jipipe.launcher.commands;

import org.hkijena.jipipe.servers.run.RunServerProcess;

/**
 * Launcher subcommand that starts the headless run server.
 * All flags are forwarded to {@link RunServerProcess#runServer(String...)}.
 */
public class ServerRunCommand {
    public static void doRunServer(java.util.List<String> argsList) {
        System.exit(RunServerProcess.runServer(argsList.toArray(new String[0])));
    }
}