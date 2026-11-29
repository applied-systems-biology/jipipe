package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AcpActivityPhaseTest {
    @Test
    void phaseReflectsInFlightTurns() {
        assertFalse(AcpActivityPhase.isActive());
        AcpActivityPhase.enter();
        assertTrue(AcpActivityPhase.isActive());
        AcpActivityPhase.exit();
        assertFalse(AcpActivityPhase.isActive());
    }

    @Test
    void exitBelowZeroFloorsAtZero() {
        // The tests run sequentially (surefire default), so the phase starts
        // at 0; a leaked exit (more exits than enters) must not drive the
        // counter negative (which would make the next enter() read as
        // inactive) - it floors at 0 and logs a warning.
        AcpActivityPhase.exit();
        assertFalse(AcpActivityPhase.isActive());
        int afterFloor = AcpActivityPhase.depth();
        assertEquals(0, afterFloor, "a leaked exit must floor the counter at 0");
        // A fresh enter after a floored exit still activates the phase.
        AcpActivityPhase.enter();
        assertTrue(AcpActivityPhase.isActive());
        AcpActivityPhase.exit();
        assertFalse(AcpActivityPhase.isActive());
    }
}
