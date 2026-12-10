package org.hkijena.jipipe.launcher.commands;

public class HelpCommand {
    public static void showHelp() {
        System.out.println("\n" +
                "\n" +
                "                                                                                                    \n" +
                "  -----        ------   ------                                                                      \n" +
                "  ------------ ------ ----  ----                                                                    \n" +
                "  -----    --- ---------     ---             ##  ##   ######      ##                                \n" +
                "           ---       ---     ---             ##  ##   ##    ####  ##                                \n" +
                "           ---  ---  ---  ------             ##  ##   ##      ##          ###         ##            \n" +
                "           --- ----- --- -----               ##  ##   ##      ##  ##  ####   ##    ###  ###         \n" +
                "           ---  ---  ---                     ##  ##   ##     ###  ##  ##      ##  ##      ##        \n" +
                "    -      ---  ---  ---                     ##  ##   ########    ##  ##       ## ##########        \n" +
                "   ---     ---  ---  ---                     ##  ##   ##          ##  ##      ##  ##                \n" +
                "   ---     ---  ---  ---              ##    ##   ##   ##          ##  ###    ###  ###    ###        \n" +
                "   ---     ---  --- ------              #####    ##   ##          ##  ## #####      ######          \n" +
                "    ---------   --- ------                                            ##                            \n" +
                "       ----      -- ------                                            ##                            \n" +
                "                                                                                                    \n" +
                "\n\n");
        System.out.println("JIPipe CLI https://www.jipipe.org/");
        System.out.println("Developed by Applied Systems Biology, HKI Jena, Germany");
        System.out.println();
        System.out.println("<no arguments>");
        System.out.println("    Runs the JIPipe GUI");
        System.out.println("gui");
        System.out.println("    Runs the JIPipe GUI");
        System.out.println("run <options>");
        System.out.println("    Runs a project file and writes outputs to the specified directory.");
        System.out.println("    --project <Project file>                                                       Sets the project file to run");
        System.out.println();
        System.out.println("    Optional parameters:");
        System.out.println("    --output-folder <Output folder>                                                Sets the output directory (if not set, will use a temporary directory)");
        System.out.println("    --num-threads <N=1,2,...>                                                      Sets the maximum number of threads for parallelization");
        System.out.println("    --overwrite-parameters <JSON file>                                             Overrides parameters (global and node) from a JSON file (key to value pairing)");
        System.out.println("    --P<Node ID>/<Parameter ID> <Parameter Value (JSON)>                           Overrides one parameter from the specified JSON data");
        System.out.println("    --P/<Global Parameter ID> <Parameter Value (JSON)>                             Overrides a global parameter from the specified JSON data");
        System.out.println("    --overwrite-user-paths <JSON file>                                             Read user path overrides from a JSON file (object with key to value pairing)");
        System.out.println("    --overwrite-user-directories <JSON file>                                       Read user path overrides from a JSON file (object with key to value pairing). Deprecated.");
        System.out.println("    --U<User path key> <User path value>                                           Overrides one user path key with the specified path");
        System.out.println("    --output-results <all/none/only-compartment-outputs>                           Determines which standard JIPipe outputs are written (default: all)");
        System.out.println();
        System.out.println("    Advanced settings:");
        System.out.println("    --verbose                                                                      Print all initialization logs (a lot of text)");
        System.out.println("    --profile-dir                                                                  Sets the directory for the JIPipe profile (location of settings, artifacts, etc.)");
        System.out.println("    --fast-init                                                                    Skips the validation steps to make the JIPipe initialization faster");
        System.out.println();
        System.out.println("build-embedding-db <options>");
        System.out.println("    Builds a node embedding database (JEMB file) for the AI search from the full node registry. Requires a local ONNX embedding model.");
        System.out.println("    --model <ONNX model file>                                                      Sets the ONNX model file (model.onnx). If the model was exported with external data, the data file (model.onnx_data) must sit next to it");
        System.out.println("    --tokenizer <Tokenizer file>                                                   Sets the HuggingFace tokenizer file (tokenizer.json)");
        System.out.println("    --output <JEMB file>                                                           Sets the output database file");
        System.out.println();
        System.out.println("    Optional parameters:");
        System.out.println("    --model-id <Model ID>                                                          Sets the model ID recorded in the database (default: the ID derived for the default embedding model artifact)");
        System.out.println("    --threads <N=1,2,...>                                                          Sets the number of entries embedded in parallel (default: 1). Values above 1 assume the embedding model tolerates concurrent embedding calls (the shared tokenizer carries no documented thread-safety guarantee), so 1 is the safe choice");
        System.out.println("    --kdb-output <directory>                                                       Also pre-calculates the packaged knowledge base corpus vectors into this directory (one file per entry); the runtime serves them from the embedding model bundle's kdb-embeddings directory instead of computing them");
        System.out.println("    --kdb-index-output <file>                                                      Generates the KDB retrieval artifact (jipipe-kdb-index-1 format, no model required) from the packaged corpus and the curated queries into this file: token streams, relation edges, and a per-query behavior snapshot; the binary findability check gates the write, and the written file is verified against a regeneration before the run reports success");
        System.out.println();
        System.out.println("    Advanced settings:");
        System.out.println("    --verbose                                                                      Print all initialization logs (a lot of text)");
        System.out.println();
        System.out.println("create-ro-crate <options>");
        System.out.println("    Creates an RO-Crate from a JIPipe project file.");
        System.out.println("    --project <Project file>                                                       Sets the project file");
        System.out.println("    --output <Output ZIP file>                                                     Sets the output RO-Crate ZIP file");
        System.out.println();
        System.out.println("    Optional parameters:");
        System.out.println("    --U<User path key> <User path value>                                           Overrides one user path key with the specified path");
        System.out.println();
        System.out.println("    Advanced settings:");
        System.out.println("    --verbose                                                                      Print all initialization logs (a lot of text)");
        System.out.println("    --profile-dir                                                                  Sets the directory for the JIPipe profile (location of settings, artifacts, etc.)");
        System.out.println("    --fast-init                                                                    Skips the validation steps to make the JIPipe initialization faster");
        System.out.println();
        System.out.println("    Renders the pipeline and saves the output to a PNG file.");
        System.out.println("    --project <Project file>                                                       Sets the project file to render");
        System.out.println("    --compartment <Name/UUID>                                                      The name or UUID of the compartment");
        System.out.println("    --output <PNG file>                                                            Sets the output PNG file");
        System.out.println();
        System.out.println("install-artifacts <options>");
        System.out.println("    Downloads and deploys all compatible artifacts for the current system.");
        System.out.println("    Set JIPIPE_OVERRIDE_USER_ARTIFACTS_DIR to control where the artifacts are installed.");
        System.out.println("    --deploy <all|none|readonly>                                                   Determines if deployment scripts are run after installation. 'all' = Deploy all, 'readonly' = Skip for artifacts that don't support read-only deployment. Defaults to 'none'.");
        System.out.println("    --query <group>.<artifact>:<version>-<classifiers>                             If provided, set the query. Can be used multiple times to add multiple queries. Supports wildcards. Defaults to '*' (download all compatible)");
        System.out.println();
        System.out.println("server run <options>");
        System.out.println("    Starts the headless run server (HTTP API for submitting and monitoring pipeline runs; see docs/run-server.md).");
        System.out.println("    --storage-dir <Directory>                                                      Sets the server's storage directory (required; holds job data, uploads, and the generated token file)");
        System.out.println();
        System.out.println("    Optional parameters:");
        System.out.println("    --port <N>                                                                     Sets the TCP port (default: 0 = pick a free port; the actual port is written to <storage-dir>/run-server/discovery.json)");
        System.out.println("    --host <Address>                                                               Sets the bind address (default: 127.0.0.1)");
        System.out.println("    --workers <N>                                                                  Sets how many runs may execute concurrently (default: 1)");
        System.out.println("    --token <Secret>                                                               Sets the bearer token (default: generated into <storage-dir>/token)");
        System.out.println("    --no-token                                                                     Disables authentication (only sensible on loopback)");
        System.out.println("    --max-upload-mb <N>                                                            Sets the per-request upload limit in MiB (default: 2048)");
        System.out.println("    --drain-seconds <N>                                                            Sets how long shutdown waits for running jobs before canceling them (default: 0)");
        System.out.println("    --retention-hours <N>                                                          Sets how long terminal jobs and upload sessions are kept before they are swept (default: 24)");
        System.out.println("    --allow-shutdown                                                               Enables POST /api/v1/shutdown (default: off)");
        System.out.println();
        System.out.println("Environment variables:");
        System.out.println("JIPIPE_OVERRIDE_USER_DIR_BASE                                                      Overrides the base directory where JIPipe looks for profiles (the directory itself will contain sub-directories for the JIPipe version)");
        System.out.println("JIPIPE_OVERRIDE_USER_ARTIFACTS_DIR                                                 Overrides the base directory where JIPipe looks for artifacts (if read-only, all utilized artifacts must be pre-installed!)");
        System.out.println("JIPIPE_OVERRIDE_SHARED_DIR                                                         Overrides the base directory where JIPipe puts miscellaneous files (e.g., CEF)");
        System.out.println("JIPIPE_OVERRIDE_SYSTEM_ARTIFACTS_DIR                                               Overrides the base directory where JIPipe looks for system-provided artifacts (read-only)");
    }
}
