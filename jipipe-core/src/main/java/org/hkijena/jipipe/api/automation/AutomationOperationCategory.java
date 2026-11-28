package org.hkijena.jipipe.api.automation;

/**
 * Functional category of an automation operation, shown in tool listings.
 */
public enum AutomationOperationCategory {
    /**
     * Reads information from the project without modifying it.
     */
    Query,
    /**
     * Modifies the project (graph, parameters, metadata).
     */
    Modify,
    /**
     * Runs the pipeline or parts of it.
     */
    Execute,
    /**
     * Reads or discards cached results. Cache operations form their own
     * permission set: cached data may represent expensive computations, so a
     * user can deny or ask on cache operations without affecting run or
     * modification grants.
     */
    Cache,
    /**
     * Renders or exports visual artifacts.
     */
    Render,
    /**
     * Introspects the automation layer itself.
     */
    Meta
}
