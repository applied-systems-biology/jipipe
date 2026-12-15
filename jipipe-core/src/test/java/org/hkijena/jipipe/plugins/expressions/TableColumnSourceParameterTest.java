/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichweite-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.plugins.expressions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Contract tests for the three column source modes (#1455).
 */
class TableColumnSourceParameterTest {

    @Test
    void defaultConstructorIsPlainColumnNameWithEmptyValue() {
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter();
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ColumnName, parameter.getKey());
        assertEquals("", parameter.getValue().getExpression());
    }

    @Test
    void plainModeResolvesAnExactColumnName() {
        org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData table = new org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData();
        table.addColumn("Area", true);
        table.addRow();
        table.setValueAt("1.0", 0, 0);
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter(
                TableColumnSourceExpressionParameter.TableSourceType.ColumnName, "Area");
        assertEquals("Area", parameter.pickOrGenerateColumn(table, new JIPipeExpressionVariablesMap()).getLabel());
    }

    @Test
    void plainModeDoesNotEvaluateExpressions() {
        // A string that would fail as an expression must still resolve as a name
        org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData table = new org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData();
        table.addColumn("not an expression!", true);
        table.addRow();
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter(
                TableColumnSourceExpressionParameter.TableSourceType.ColumnName, "not an expression!");
        assertEquals("not an expression!", parameter.pickOrGenerateColumn(table, new JIPipeExpressionVariablesMap()).getLabel());
    }

    @Test
    void plainModeFailsForUnknownColumnWithoutFallback() {
        org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData table = new org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData();
        table.addColumn("Area", true);
        table.addRow();
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter(
                TableColumnSourceExpressionParameter.TableSourceType.ColumnName, "Missing");
        assertThrows(Exception.class, () -> parameter.pickOrGenerateColumn(table, new JIPipeExpressionVariablesMap()));
    }

    @Test
    void modeSwitchKeepsTheRawValue() {
        TableColumnSourceExpressionParameter parameter = new TableColumnSourceExpressionParameter(
                TableColumnSourceExpressionParameter.TableSourceType.ExistingColumn, "\"Area\"");
        parameter.setKey(TableColumnSourceExpressionParameter.TableSourceType.ColumnName);
        assertEquals("\"Area\"", parameter.getValue().getExpression());
        parameter.setKey(TableColumnSourceExpressionParameter.TableSourceType.Generate);
        assertEquals("\"Area\"", parameter.getValue().getExpression());
    }

    @Test
    void legacyExistingColumnRoundTripsVerbatim() {
        String json = "{\"key\": \"ExistingColumn\", \"value\": {\"expression\": \"Area\"}}";
        TableColumnSourceExpressionParameter parameter = org.hkijena.jipipe.utils.json.JsonUtils.readFromString(
                json, TableColumnSourceExpressionParameter.class);
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ExistingColumn, parameter.getKey());
        assertEquals("Area", parameter.getValue().getExpression());
        String out = org.hkijena.jipipe.utils.json.JsonUtils.toJsonString(parameter);
        assertTrue(out.contains("\"ExistingColumn\""), "re-saving must write the stored key verbatim: " + out);
    }

    @Test
    void columnNameRoundTrips() {
        String json = "{\"key\": \"ColumnName\", \"value\": {\"expression\": \"Area\"}}";
        TableColumnSourceExpressionParameter parameter = org.hkijena.jipipe.utils.json.JsonUtils.readFromString(
                json, TableColumnSourceExpressionParameter.class);
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ColumnName, parameter.getKey());
        String out = org.hkijena.jipipe.utils.json.JsonUtils.toJsonString(parameter);
        assertTrue(out.contains("\"ColumnName\""), "re-saving must write the new key: " + out);
    }

    @Test
    void legacyBareStringValueUpgradesToTheValueExpression() {
        // Old projects can carry the value as a bare string (the expression
        // deserializer's textual branch); it must load as the expression, verbatim
        String json = "{\"key\": \"ExistingColumn\", \"value\": \"Area\"}";
        TableColumnSourceExpressionParameter parameter = org.hkijena.jipipe.utils.json.JsonUtils.readFromString(
                json, TableColumnSourceExpressionParameter.class);
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ExistingColumn, parameter.getKey());
        assertEquals("\"Area\"", parameter.getValue().getExpression());
    }
}
