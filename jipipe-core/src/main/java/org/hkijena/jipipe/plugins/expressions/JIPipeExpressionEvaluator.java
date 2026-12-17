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

package org.hkijena.jipipe.plugins.expressions;

import com.fathzer.soft.javaluator.*;
import com.google.common.collect.ImmutableList;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.service.components.JIPipeExpressionFunctionsServiceComponent;
import org.hkijena.jipipe.api.validation.JIPipeValidationRuntimeException;
import org.hkijena.jipipe.plugins.expressions.constants.*;
import org.hkijena.jipipe.plugins.expressions.operators.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Describes basic properties of a {@link DefaultExpressionParameter}
 */
public class JIPipeExpressionEvaluator extends ExpressionEvaluator {
    public static final ExpressionConstant CONSTANT_NULL = new NullConstant();
    public static final ExpressionConstant CONSTANT_NEWLINE = new NewLineConstant();
    public static final ExpressionConstant CONSTANT_TRUE = new BooleanTrueConstant();
    public static final ExpressionConstant CONSTANT_FALSE = new BooleanFalseConstant();
    public static final ExpressionConstant CONSTANT_PI = new NumericPiConstant();
    public static final ExpressionConstant CONSTANT_TAU = new NumericTauConstant();
    public static final ExpressionConstant CONSTANT_E = new NumericEulerConstant();
    public static final ExpressionConstant CONSTANT_POSITIVE_INFINITY = new NumericInfinityConstant();
    public static final ExpressionConstant CONSTANT_NEGATIVE_INFINITY = new NumericNegativeInfinityConstant();
    public static final ExpressionConstant CONSTANT_NAN = new NumericNaNInfinityConstant();
    public static final ExpressionOperator OPERATOR_NEGATE_SYMBOL = new LogicalNotOperator("!", 3);
    public static final ExpressionOperator OPERATOR_NEGATE_TEXT = new LogicalNotOperator("NOT", 3);
    public static final ExpressionOperator OPERATOR_AND_SYMBOL = new LogicalAndOperator("&", 2);
    public static final ExpressionOperator OPERATOR_AND_TEXT = new LogicalAndOperator("AND", 2);
    public static final ExpressionOperator OPERATOR_OR_SYMBOL = new LogicalOrOperator("|", 1);
    public static final ExpressionOperator OPERATOR_OR_TEXT = new LogicalOrOperator("OR", 1);
    public static final ExpressionOperator OPERATOR_XOR_TEXT = new LogicalXOrOperator("XOR", 2);
    public static final ExpressionOperator OPERATOR_NUMERIC_EQUALS = new EqualityPredicateOperator("==", 5);
    public static final ExpressionOperator OPERATOR_NUMERIC_EQUALS_TEXT = new EqualityPredicateOperator("EQUALS", 5);
    public static final ExpressionOperator OPERATOR_NUMERIC_UNEQUALS = new InequalityPredicateOperator("!=", 5);
    public static final ExpressionOperator OPERATOR_NUMERIC_UNEQUALS_TEXT = new InequalityPredicateOperator("UNEQUAL", 5);
    public static final ExpressionOperator OPERATOR_NUMERIC_LESS_THAN = new NumericLessThanPredicateOperator(5);
    public static final ExpressionOperator OPERATOR_NUMERIC_GREATER_THAN = new NumericGreaterThanPredicateOperator(5);
    public static final ExpressionOperator OPERATOR_NUMERIC_LESS_THAN_OR_EQUAL = new NumericLessThanOrEqualPredicateOperator(5);
    public static final ExpressionOperator OPERATOR_NUMERIC_GREATER_THAN_OR_EQUAL = new NumericGreaterThanOrEqualPredicateOperator(5);
    public static final ExpressionOperator OPERATOR_NUMERIC_STRING_PLUS = new AdditionFunctionOperator(6);
    public static final ExpressionOperator OPERATOR_NUMERIC_MINUS = new SubtractionFunctionOperator(6);
    public static final ExpressionOperator OPERATOR_NUMERIC_MULTIPLY = new NumericMultiplyFunctionOperator(7);
    public static final ExpressionOperator OPERATOR_NUMERIC_DIVIDE = new NumericDivideFunctionOperator(7);
    public static final ExpressionOperator OPERATOR_NUMERIC_MODULO = new NumericModuloFunctionOperator(7);
    public static final ExpressionOperator OPERATOR_NUMERIC_EXPONENT = new NumericExponentFunctionOperator();
    public static final Operator OPERATOR_NUMERIC_NEGATE = new Operator("-", 1, Operator.Associativity.RIGHT, 11);
    public static final Operator OPERATOR_NUMERIC_NEGATE_HIGH = new Operator("-", 1, Operator.Associativity.RIGHT, 12);
    public static final ExpressionOperator OPERATOR_STRING_CONTAINS = new ContainsOperator(6);
    public static final ExpressionOperator OPERATOR_STRING_CONTAINS2 = new ContainsOperator2(6);
    public static final ExpressionOperator OPERATOR_VARIABLE_EXISTS = new VariableExistsOperator(7);
    public static final ExpressionOperator OPERATOR_VARIABLE_RESOLVE = new ResolveVariableOperator(10);
    public static final ExpressionOperator OPERATOR_ELEMENT_ACCESS_TEXT = new ElementAccessOperator("AT", 9);
    public static final ExpressionOperator OPERATOR_ELEMENT_ACCESS_SYMBOL = new ElementAccessOperator("@", 9);
    public static final ExpressionOperator OPERATOR_STATEMENT = new StatementOperator(-99999);

    public static final ExpressionOperator OPERATOR_PAIR = new PairOperator(-1000);

    private final Set<String> knownOperatorTokens = new HashSet<>();
    private final List<String> knownNonAlphanumericOperatorTokens = new ArrayList<>();

    public JIPipeExpressionEvaluator() {
        super(createParameters());
        for (Operator operator : getOperators()) {
            knownOperatorTokens.add(operator.getSymbol());
            if (!operator.getSymbol().matches("[A-Za-z0-9_]+")) {
                knownNonAlphanumericOperatorTokens.add(operator.getSymbol());
            }
        }
        knownNonAlphanumericOperatorTokens.sort(Comparator.comparing(String::length).reversed());
    }

    public static Parameters createParameters() {
        Parameters parameters = new Parameters();
        parameters.addFunctionBracket(BracketPair.PARENTHESES);
        parameters.addExpressionBracket(BracketPair.PARENTHESES);

        parameters.add(OPERATOR_STATEMENT);
        parameters.add(OPERATOR_PAIR);

        parameters.add(CONSTANT_NULL);
        parameters.add(CONSTANT_TRUE);
        parameters.add(CONSTANT_FALSE);
        parameters.add(CONSTANT_NEWLINE);
        parameters.add(CONSTANT_E);
        parameters.add(CONSTANT_PI);
        parameters.add(CONSTANT_TAU);
        parameters.add(CONSTANT_POSITIVE_INFINITY);
        parameters.add(CONSTANT_NEGATIVE_INFINITY);
        parameters.add(CONSTANT_NAN);

        // Add boolean operators
        parameters.add(OPERATOR_NEGATE_SYMBOL);
        parameters.add(OPERATOR_NEGATE_TEXT);
        parameters.add(OPERATOR_AND_SYMBOL);
        parameters.add(OPERATOR_AND_TEXT);
        parameters.add(OPERATOR_OR_SYMBOL);
        parameters.add(OPERATOR_OR_TEXT);
        parameters.add(OPERATOR_XOR_TEXT);
        parameters.add(OPERATOR_NUMERIC_EQUALS);
        parameters.add(OPERATOR_NUMERIC_LESS_THAN);
        parameters.add(OPERATOR_NUMERIC_GREATER_THAN);
        parameters.add(OPERATOR_NUMERIC_LESS_THAN_OR_EQUAL);
        parameters.add(OPERATOR_NUMERIC_GREATER_THAN_OR_EQUAL);
        parameters.add(OPERATOR_NUMERIC_EQUALS_TEXT);
        parameters.add(OPERATOR_NUMERIC_UNEQUALS);
        parameters.add(OPERATOR_NUMERIC_UNEQUALS_TEXT);

        // Add numeric operators
        parameters.add(OPERATOR_NUMERIC_STRING_PLUS);
        parameters.add(OPERATOR_NUMERIC_MINUS);
        parameters.add(OPERATOR_NUMERIC_MULTIPLY);
        parameters.add(OPERATOR_NUMERIC_DIVIDE);
        parameters.add(OPERATOR_NUMERIC_MODULO);
        parameters.add(OPERATOR_NUMERIC_EXPONENT);
        parameters.add(OPERATOR_NUMERIC_NEGATE);

        // Add string operators
        parameters.add(OPERATOR_STRING_CONTAINS);
        parameters.add(OPERATOR_STRING_CONTAINS2);

        // Add variable operators
        parameters.add(OPERATOR_VARIABLE_EXISTS);
        parameters.add(OPERATOR_VARIABLE_RESOLVE);
        parameters.add(OPERATOR_ELEMENT_ACCESS_TEXT);
        parameters.add(OPERATOR_ELEMENT_ACCESS_SYMBOL);

        // Add operators from JIPipe (if available)
        if (JIPipe.getInstance() != null) {
            for (JIPipeExpressionFunctionsServiceComponent.ExpressionFunctionEntry functionEntry : JIPipe.getInstance().getExpressionFunctions().getRegisteredExpressionFunctions().values()) {
                parameters.add(functionEntry.getFunction());
            }
        }

        return parameters;
    }

    /**
     * Escapes a variable name into a valid expression
     *
     * @param variableName the variable name
     * @return an expression that evaluates the variable
     */
    public static String escapeVariable(String variableName) {
        if (variableName.contains(" ") || variableName.contains("(") || variableName.contains(")"))
            variableName = "$\"" + JIPipeExpressionEvaluator.escapeString(variableName) + "\"";
        else {
            List<String> tokens = JIPipeExpressionParameter.getEvaluatorInstance().getKnownNonAlphanumericOperatorTokens();
            boolean processed = false;
            for (String token : tokens) {
                if (variableName.contains(token)) {
                    variableName = "$\"" + JIPipeExpressionEvaluator.escapeString(variableName) + "\"";
                    processed = true;
                    break;
                }
            }
            if (!processed) {
                for (Operator operator : JIPipeExpressionParameter.getEvaluatorInstance().getOperators()) {
                    if (operator.getSymbol().equals(variableName)) {
                        variableName = "$\"" + JIPipeExpressionEvaluator.escapeString(variableName) + "\"";
                        processed = true;
                        break;
                    }
                }
            }
            if (!processed) {
                for (Constant constant : JIPipeExpressionParameter.getEvaluatorInstance().getConstants()) {
                    if (constant.getName().equals(variableName)) {
                        variableName = "$\"" + JIPipeExpressionEvaluator.escapeString(variableName) + "\"";
                        processed = true;
                        break;
                    }
                }
            }
        }
        return variableName;
    }

    /**
     * Escapes a string, so it can be used within quotes
     *
     * @param string the string
     * @return string with quotes and backslashes escaped
     */
    public static String escapeString(String string) {
        return string.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /**
     * Deep-copies an object.
     * Supports handling {@link Collection} and {@link Map}
     *
     * @param object the object
     * @return the copy
     */
    public static Object deepCopyObject(Object object) {
        if (object == null)
            return null;
        if (object instanceof Collection) {
            List<Object> result = new ArrayList<>();
            Collection<?> collection = (Collection<?>) object;
            for (Object item : collection) {
                result.add(deepCopyObject(item));
            }
            return result;
        } else if (object instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) object;
            Map<Object, Object> result = new HashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(deepCopyObject(entry.getKey()), deepCopyObject(entry.getValue()));
            }
            return result;
        } else {
            return object;
        }
    }

    public static String unescapeString(String escapedString) {
        escapedString = escapedString.trim();
        if (!escapedString.startsWith("\"")) {
            escapedString = "\"" + escapedString + "\"";
        }
        return org.hkijena.jipipe.utils.StringUtils.nullToEmpty(JIPipeExpressionParameter.getEvaluatorInstance().evaluate(escapedString, new JIPipeExpressionVariablesMap()));
    }

    public List<String> tokenize(String expression, boolean includeQuotesAsToken, boolean includeQuotesIntoToken) {
        List<TokenSpan> spans = tokenizeWithPositions(expression, includeQuotesAsToken, includeQuotesIntoToken);
        List<String> tokens = new ArrayList<>(spans.size());
        for (TokenSpan span : spans) {
            tokens.add(span.text());
        }
        return tokens;
    }

    /**
     * A token with its position in the source expression (#1124: squiggle
     * positions for the editor parser adapter).
     */
    public record TokenSpan(String text, int startOffset, int endOffset) {
        public int length() {
            return endOffset - startOffset;
        }
    }

    /**
     * Tokenizes the expression like {@link #tokenize(String, boolean, boolean)}
     * and records each token's start and end offset in the source string.
     * The token texts and order are identical to the plain tokenizer.
     */
    public List<TokenSpan> tokenizeWithPositions(String expression, boolean includeQuotesAsToken, boolean includeQuotesIntoToken) {
        StringBuilder buffer = new StringBuilder();
        boolean isQuoted = false;
        boolean escape = false;
        int expressionEscape = 0;
        int arrayAccessBracketDepth = 0;
        AtomicBoolean resolveVariable = new AtomicBoolean(false);
        List<TokenSpan> tokens = new ArrayList<>();
        List<Integer> tokenStarts = new ArrayList<>();
        int bufferStart = -1;
        int quoteStart = -1;
        int escapeStart = -1;

        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);

            // Expression escape behavior
            if (!isQuoted && !escape && c == '$' && i < expression.length() - 1 && expression.charAt(i + 1) == '{') {
                ++expressionEscape;
                if (expressionEscape == 1) {
                    buffer.setLength(0);
                    escapeStart = i;
                }
                i += 1; // Yes, this is ugly - we need to skip two steps
                continue;
            }
            if (expressionEscape > 0 && c == '{') {
                ++expressionEscape;
            }
            if (expressionEscape > 0 && c == '}') {
                --expressionEscape;
                if (expressionEscape <= 0) {
                    // Convert to string and flush
                    String escaped = "\"" + escapeString(buffer.toString()) + "\"";
                    tokens.add(new TokenSpan(escaped, escapeStart, i + 1));
                    buffer.setLength(0);
                } else {
                    buffer.append(c);
                }
                continue;
            }
            if (expressionEscape > 0) {
                buffer.append(c);
                continue;
            }

            // Standard behavior
            if (c == '"' && !escape) {
                if (!isQuoted) {
                    // Process buffer up until now
                    flushBufferToToken(buffer, tokens, resolveVariable, tokenStarts, bufferStart, i);
                    bufferStart = -1;
                    isQuoted = true;
                    quoteStart = i;
                } else {
                    // Add buffer as whole token
                    if (includeQuotesIntoToken) {
                        buffer.insert(0, '"');
                        buffer.append("\"");
                    }
                    int start = includeQuotesIntoToken ? quoteStart : (bufferStart >= 0 ? bufferStart : quoteStart);
                    flushBufferToToken(buffer, tokens, resolveVariable, tokenStarts, start, i + 1);
                    isQuoted = false;
                    quoteStart = -1;
                    bufferStart = -1;
                }
                if (includeQuotesAsToken) {
                    tokens.add(new TokenSpan("\"", i, i + 1));
                }
            } else if (!isQuoted && (c == ')' || c == '(' || c == ',')) {
                flushBufferToToken(buffer, tokens, resolveVariable, tokenStarts, bufferStart, i);
                bufferStart = -1;
                tokens.add(new TokenSpan("" + c, i, i + 1));
            } else if (!isQuoted && (c == ' ' || c == '\t' || c == '\n' || c == '\r')) {
                flushBufferToToken(buffer, tokens, resolveVariable, tokenStarts, bufferStart, i);
                bufferStart = -1;
            } else if (c == '\\') {
                if (escape)
                    buffer.append(c);
                escape = !escape;
                if (bufferStart < 0) {
                    bufferStart = i;
                }
            } else if (c == '"') {
                buffer.append(c);
                if (bufferStart < 0) {
                    bufferStart = i;
                }
                escape = false;
            } else if (!isQuoted && c == '$') {
                flushBufferToToken(buffer, tokens, resolveVariable, tokenStarts, bufferStart, i);
                bufferStart = -1;
                resolveVariable.set(true);
                tokens.add(new TokenSpan("" + c, i, i + 1));
            } else if (!isQuoted && c == '[') {
                flushBufferToToken(buffer, tokens, resolveVariable, tokenStarts, bufferStart, i);
                bufferStart = -1;
                tokens.add(new TokenSpan("@", i, i + 1)); // Resolve as @ operator
                ++arrayAccessBracketDepth;
            } else if (!isQuoted && c == ']' && arrayAccessBracketDepth > 0) {
                --arrayAccessBracketDepth;
                continue; // Ignore token
            } else {
                buffer.append(c);
                if (bufferStart < 0) {
                    bufferStart = i;
                }
            }
            if (!isQuoted && buffer.length() > 0) {
                String s1 = buffer.toString();
                if (i != expression.length() - 1) {
                    // Workaround <= >=
                    if (s1.endsWith("<") || s1.endsWith(">")) {
                        char next = expression.charAt(i + 1);
                        if (next == '=')
                            continue;
                    }
                    // Workaround !=
                    if (s1.endsWith("!")) {
                        char next = expression.charAt(i + 1);
                        if (next == '=')
                            continue;
                    }
                }
                for (String s : knownNonAlphanumericOperatorTokens) {
                    int i1 = s1.indexOf(s);
                    if (i1 != -1) {
                        if (i1 > 0) {
                            tokens.add(new TokenSpan(s1.substring(0, i1), bufferStart, bufferStart + i1));
                        }
                        tokens.add(new TokenSpan(s, bufferStart + i1, bufferStart + i1 + s.length()));
                        buffer.setLength(0);
                        bufferStart = -1;
                        break;
                    }
                }
            }
        }

        flushBufferToToken(buffer, tokens, resolveVariable, tokenStarts, bufferStart, expression.length());
        return tokens;
    }

    private void flushBufferToToken(StringBuilder buffer, List<TokenSpan> tokens, AtomicBoolean resolveVariable,
                                    List<Integer> tokenStarts, int startOffset, int endOffset) {
        if (buffer.length() > 0) {
            if (resolveVariable.get()) {
                // Escape on resolving a variable
                if (buffer.charAt(0) != '"' && buffer.charAt(buffer.length() - 1) != '"') {
                    buffer.insert(0, '"');
                    buffer.append('"');
                }
            }
            tokens.add(new TokenSpan(buffer.toString(), startOffset, endOffset));
            buffer.setLength(0);
        }
        resolveVariable.set(false);
    }

    @Override
    protected Iterator<String> tokenize(String expression) {
        return tokenize(expression, false, true).iterator();
    }

    @Override
    public Object evaluate(String expression, Object evaluationContext) {
        JIPipeExpressionVariablesMap expressionVariables = (JIPipeExpressionVariablesMap) evaluationContext;
        try {
            expression = StringUtils.stripEnd(expression.trim(), ";");
            if (expression.isEmpty())
                return true;
            return super.evaluate(expression, evaluationContext);
        } catch (Exception e) {
            throw new JIPipeValidationRuntimeException(e,
                    "Error while evaluating expression " + expression,
                    "The expression could not be evaluated. Available variables are:\n\n" + expressionVariables.entrySet().stream()
                            .map(kv -> "‣ " + kv.getKey() + " \t\t= " + kv.getValue()).collect(Collectors.joining("\n\n")),
                    "Please check if the expression is correct.");
        }
    }

    @Override
    protected Object evaluate(Function function, Iterator<Object> arguments, Object evaluationContext) {
        if (function instanceof ExpressionFunction) {
            return ((ExpressionFunction) function).evaluate(ImmutableList.copyOf(arguments), (JIPipeExpressionVariablesMap) evaluationContext);
        } else {
            throw new UnsupportedOperationException();
        }
    }

    @Override
    protected Object evaluate(Constant constant, Object evaluationContext) {
        if (constant instanceof ExpressionConstant) {
            return ((ExpressionConstant) constant).getValue();
        } else {
            throw new UnsupportedOperationException("Unsupported constant: " + constant.getName());
        }
    }

    @Override
    protected Object evaluate(Operator operator, Iterator<Object> operands, Object evaluationContext) {
        if (operator instanceof ExpressionOperator) {
            return ((ExpressionOperator) operator).evaluate(operands, (JIPipeExpressionVariablesMap) evaluationContext);
        } else if (operator == OPERATOR_NUMERIC_NEGATE || operator == OPERATOR_NUMERIC_NEGATE_HIGH) {
            // The operand can be any external variable value (Integer, Long, Float, String, Boolean, ...),
            // so convert it with the same ladder the binary numeric operators use instead of
            // blindly casting it to a boxed Double.
            return -NumericFunctionOperator.toDouble(operands.next());
        }
        throw new UnsupportedOperationException();
    }

    /**
     * Result of a position-aware syntax check (#1124).
     */
    public static final class SyntaxCheckResult {
        private final String message;
        private final int startOffset;
        private final int length;

        public SyntaxCheckResult(String message, int startOffset, int length) {
            this.message = message;
            this.startOffset = startOffset;
            this.length = length;
        }

        public String getMessage() {
            return message;
        }

        public int getStartOffset() {
            return startOffset;
        }

        public int getLength() {
            return length;
        }
    }

    /**
     * Checks the syntax of an expression.
     *
     * @return the exception that was thrown if some error was returned. Null if syntax is correct.
     */
    public Exception checkSyntax(String expression) {
        SyntaxCheckResult result = checkSyntaxDetailed(expression);
        if (result == null)
            return null;
        return new IllegalArgumentException(result.getMessage());
    }

    /**
     * Checks the syntax of an expression and reports the offending token's
     * position, for editor squiggles (#1124).
     *
     * @return null if the syntax is correct, otherwise the error with the
     * token offset and length in the source expression
     */
    public SyntaxCheckResult checkSyntaxDetailed(String expression) {
        int quoteStack = 0;
        int paraStack = 0;
        int bracketsStack = 0;
        boolean canLiteral = true;
        List<TokenSpan> tokens = tokenizeWithPositions(expression, true, true);
        int firstOpenParen = -1;
        int firstOpenBracket = -1;
        int firstOpenQuote = -1;
        for (TokenSpan span : tokens) {
            String token = span.text();
            switch (token) {
                case "(":
                    if (paraStack == 0)
                        firstOpenParen = span.startOffset();
                    ++paraStack;
                    canLiteral = true;
                    break;
                case ")":
                    if (paraStack <= 0)
                        return new SyntaxCheckResult("Unmatched parentheses!", span.startOffset(), span.length());
                    --paraStack;
                    break;
                case "[":
                    if (bracketsStack == 0)
                        firstOpenBracket = span.startOffset();
                    ++bracketsStack;
                    canLiteral = true;
                    break;
                case "]":
                    if (bracketsStack <= 0)
                        return new SyntaxCheckResult("Unmatched brackets!", span.startOffset(), span.length());
                    --bracketsStack;
                    break;
                case ",":
                    canLiteral = true;
                    break;
                case "\"":
                    if (quoteStack == 0) {
                        ++quoteStack;
                        firstOpenQuote = span.startOffset();
                    } else if (quoteStack == 1)
                        --quoteStack;
                    else
                        return new SyntaxCheckResult("Unmatched double quotes!", span.startOffset(), span.length());
                    break;
                default: {
                    if (knownOperatorTokens.contains(token))
                        canLiteral = true;
                    else if (!canLiteral) {
                        return new SyntaxCheckResult("Literal follows another literal!", span.startOffset(), span.length());
                    } else {
                        canLiteral = false;
                    }
                }
            }
        }
        if (quoteStack != 0)
            return new SyntaxCheckResult("Unmatched double quotes!", firstOpenQuote, Math.max(1, expression.length() - firstOpenQuote));
        if (paraStack != 0)
            return new SyntaxCheckResult("Unmatched parentheses!", firstOpenParen, Math.max(1, expression.length() - firstOpenParen));
        if (bracketsStack != 0)
            return new SyntaxCheckResult("Unmatched brackets!", firstOpenBracket, Math.max(1, expression.length() - firstOpenBracket));
        return null;
    }

    @Override
    protected Object toValue(String literal, Object evaluationContext) {
        JIPipeExpressionVariablesMap variableSet = (JIPipeExpressionVariablesMap) evaluationContext;
        if (NumberUtils.isCreatable(literal))
            return NumberUtils.createDouble(literal);
        else if (literal.length() >= 2 && literal.startsWith("\"") && literal.endsWith("\""))
            return literal.substring(1, literal.length() - 1);
        else {
            Object variable = variableSet.get(literal);
            if (variable == null) {
                throw new JIPipeValidationRuntimeException(new NullPointerException(), "Unable to find variable '" + literal + "' in expression",
                        "Your expression has a variable '" + literal + "', but it does not exist",
                        "Check if the variable exists. If you intended to create a string, put double quotes around it.");
            }
            return variable;
        }
    }

    public List<String> getKnownNonAlphanumericOperatorTokens() {
        return knownNonAlphanumericOperatorTokens;
    }
}
