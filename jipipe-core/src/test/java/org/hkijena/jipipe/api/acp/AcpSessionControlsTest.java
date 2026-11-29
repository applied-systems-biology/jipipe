package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AcpSessionControlsTest {

    @Test
    void modelOptionOfFindsModelCategorySelect() {
        AcpSchema.SessionConfigSelect model = AcpSchema.SessionConfigSelect.model("model", "Model", "m1",
                List.of(new AcpSchema.SessionConfigSelectOption("m1", "M1"),
                        new AcpSchema.SessionConfigSelectOption("m2", "M2")));
        AcpSchema.SessionConfigSelect effort = AcpSchema.SessionConfigSelect.builder()
                .id("effort").name("Effort").category(AcpSchema.SessionConfigOptionCategory.THOUGHT_LEVEL)
                .currentValue("low")
                .options(List.of(new AcpSchema.SessionConfigSelectOption("low", "Low"))).build();

        assertSame(model, AcpSessionManager.modelOptionOf(List.of(effort, model)));
        assertNull(AcpSessionManager.modelOptionOf(List.of(effort)));
        assertNull(AcpSessionManager.modelOptionOf(List.of()));
        assertNull(AcpSessionManager.modelOptionOf(null));
    }

    @Test
    void applyConfigOptionsPrefersUpdatedNonNull() {
        AcpSchema.SessionConfigSelect current = AcpSchema.SessionConfigSelect.model("model", "Model", "m1",
                List.of(new AcpSchema.SessionConfigSelectOption("m1", "M1")));
        AcpSchema.SessionConfigSelect updated = AcpSchema.SessionConfigSelect.model("model", "Model", "m2",
                List.of(new AcpSchema.SessionConfigSelectOption("m1", "M1"),
                        new AcpSchema.SessionConfigSelectOption("m2", "M2")));

        List<AcpSchema.SessionConfigOption> result = AcpSessionManager.applyConfigOptions(
                List.of(current), List.of(updated));
        assertEquals(1, result.size());
        assertEquals("m2", ((AcpSchema.SessionConfigSelect) result.get(0)).currentValue());

        List<AcpSchema.SessionConfigOption> unchanged = AcpSessionManager.applyConfigOptions(
                List.of(current), null);
        assertEquals(1, unchanged.size());
        assertEquals("m1", ((AcpSchema.SessionConfigSelect) unchanged.get(0)).currentValue());
    }

    @Test
    void withCurrentModeSwapsOnlyTheCurrentId() {
        AcpSchema.SessionModeState state = new AcpSchema.SessionModeState("chat",
                List.of(new AcpSchema.SessionMode("chat", "Chat", null),
                        new AcpSchema.SessionMode("plan", "Plan", null)));
        AcpSchema.SessionModeState switched = AcpSessionManager.withCurrentMode(state, "plan");
        assertEquals("plan", switched.currentModeId());
        assertEquals(2, switched.availableModes().size());
        assertNull(AcpSessionManager.withCurrentMode(null, "plan"));
    }
}
