# Transcript 7 round: plot column docs, readable run failures, query_data signals

Source: `/home/ruman/tmp/session-transcript-7.json` (stopped by the user) plus the
user's IntelliJ log from the same session. The agent had the pipeline data right
and could not understand the plot column parameters.

## Root causes (all verified against code)

1. The plot column contract never reaches the agent surface. `get_node_docs` lists
   only leaf parameter accesses; the `input-columns` group documentation (select
   existing column by name in double quotes, generate by per-row expression) and
   the `TableColumnSourceExpressionParameter` type documentation are dropped. The
   agent guessed the encoding across 211 thoughts and finally reverse-engineered
   the parameter from the JIPipe source and shipped example projects (the stop
   reason).
2. The bar plot declares `Value`, `Category`, `Group`; `runIteration` resolves
   every declared column, and the default empty expression can never resolve.
   Nothing validates the columns before the run; the failure surfaced at
   `pickOrGenerateColumn:150` as "Could not find column!" - without the node or
   column name.
3. The run failure was unreadable: `JIPipeGraphRun.run:271` wraps the validation
   exception in a plain `RuntimeException`, `AutomationRunQueue` only inspects the
   top exception, and `JIPipeValidationRuntimeException(entry)` has a null
   message. Job error and logs showed the class-name chain; `get_errors` stayed
   empty. The real entry never reached the agent.
4. `query_data` caps `rows` at `limit` with no truncation flag; the agent read the
   capped response as an accumulating cache ("failed runs appended instead of
   replacing" - false: `JIPipeLocalProjectMemoryCache.store` replaces per slot)
   and burned a `clear_cache` cycle.
5. `FindParticles2D` "Black background" doc mixes frames ("the background is
   assumed to be black" vs "black pixels are extracted"); the agent configured the
   wrong polarity, produced one giant background ROI, and spent two diagnostic
   rounds on the thumbnail.

## Tasks (TDD, engine-level tests only)

1. Core: `JIPipeValidationRuntimeException.getMessage()` summarizes the report
   entry titles; `AutomationRunQueue` interrupted handler walks the cause chain to
   the nearest `JIPipeValidationRuntimeException`, logs its entries, and falls
   back to the first non-null cause message. Tests: AutomationRunQueueTest,
   JIPipeValidationRuntimeExceptionTest.
2. Core: `query_data` adds `truncated` for capped responses; description teaches
   that `rowCount` is the full count. Test: QueryOperationsTest.
3. Core + plots: `get_node_docs` emits parameter-group entries (tree child nodes
   with documentation, e.g. `input-columns` with the quoting rule) and appends the
   parameter type's own documentation to leaf entries. Tests: InfoOperationsTest
   (core mechanism), PlotNodeDocsTest (plots module: the plot node's docs carry
   the contract).
4. Plots: `PlotTables2Algorithm.runIteration` (and the deprecated
   `PlotTablesAlgorithm`) wrap `pickOrGenerateColumn` failures in a validation
   exception naming the node and the column. Test in the plots module.
5. Texts: `FindParticles2D` black-background polarity contract; the
   `input-columns` group documentation states the must-resolve rule; agents-block
   bullet on plot column expressions.

Verification: `mvn -pl jipipe-core -am test`, plots + launcher module tests, dash
check, commit. Push + MR only after explicit user confirmation.
