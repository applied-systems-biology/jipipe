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

package org.hkijena.jipipe.api.validation;

import org.hkijena.jipipe.api.validation.contexts.UnspecifiedValidationReportContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The transcript-7 run failure printed "java.lang.RuntimeException:
 * JIPipeValidationRuntimeException: JIPipeValidationRuntimeException" into
 * every log: the exception carries a full validation report, but its message
 * was null, so each wrapping layer rendered the class name. The message must
 * summarize the report entries.
 */
class JIPipeValidationRuntimeExceptionTest {

    @Test
    void theMessageSummarizesTheReportEntryTitles() {
        JIPipeValidationReport report = new JIPipeValidationReport();
        new UnspecifiedValidationReportContext().error()
                .title("Could not find column!")
                .explanation("You entered the expression '', but it did not yield in a column.")
                .report(report);
        JIPipeValidationRuntimeException exception = new JIPipeValidationRuntimeException(report);

        String message = exception.getMessage();
        assertTrue(message != null && message.contains("Could not find column!"),
                "the message must carry the entry title: " + message);
    }

    @Test
    void theMessageCarriesTheEntryOfTheEntryConstructor() {
        JIPipeValidationReportEntry entry = new JIPipeValidationReportEntry(
                JIPipeValidationReportEntryLevel.Error,
                new UnspecifiedValidationReportContext(),
                "Could not find column!",
                "You entered the expression '', but it did not yield in a column.",
                "Check if the expression is correct.");
        JIPipeValidationRuntimeException exception = new JIPipeValidationRuntimeException(entry);

        String message = exception.getMessage();
        assertTrue(message != null && message.contains("Could not find column!"),
                "the message must carry the entry title: " + message);
    }

    @Test
    void anEmptyReportKeepsANullMessage() {
        JIPipeValidationRuntimeException exception = new JIPipeValidationRuntimeException(new JIPipeValidationReport());
        assertNull(exception.getMessage(), "no entries: no summary");
    }

    /**
     * The wrapping layers (JIPipeGraphRun wraps node failures into a
     * RuntimeException) render toString(): the summary must appear there, so
     * the IntelliJ log and the desktop dialog read "Validation failed: ..."
     * instead of the bare class name.
     */
    @Test
    void theToStringCarriesTheSummary() {
        JIPipeValidationReport report = new JIPipeValidationReport();
        new UnspecifiedValidationReportContext().error()
                .title("Could not find column!")
                .explanation("Empty.")
                .report(report);
        RuntimeException wrapped = new RuntimeException(new JIPipeValidationRuntimeException(report));

        String text = wrapped.toString();
        assertTrue(text.contains("Could not find column!"),
                "the wrapping exception renders the cause's summary: " + text);
    }
}
