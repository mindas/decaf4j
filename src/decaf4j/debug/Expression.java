package decaf4j.debug;

import java.util.List;

/**
 * A Java expression typed into the debugger, taken apart: names, {@code this}, literals, field access, array
 * elements, method calls, unary and binary operators and {@code ?:}. Casts, {@code new}, lambdas, {@code instanceof}
 * and assignments are not taken.
 */
public sealed interface Expression {

    value record Literal(Object value) implements Expression {
    }

    value record Name(String name) implements Expression {
    }

    value record This() implements Expression {
    }

    value record FieldAccess(Expression target, String name) implements Expression {
    }

    value record ArrayElement(Expression array, Expression index) implements Expression {
    }

    /**
     * A method call; {@code target} is null for a call without one, as {@code size()} inside a method of the list.
     */
    value record Call(Expression target, String name, List<Expression> arguments) implements Expression {

        public Call {
            arguments = List.copyOf(arguments);
        }
    }

    value record Unary(String operator, Expression operand) implements Expression {
    }

    value record Binary(String operator, Expression left, Expression right) implements Expression {
    }

    value record Conditional(Expression condition, Expression then, Expression otherwise) implements Expression {
    }

    /**
     * Takes an expression apart. Throws {@link IllegalArgumentException}, saying what is wrong and where, when it is not
     * one this debugger evaluates.
     */
    static Expression parse(String text) {
        return ExpressionParser.parse(text);
    }
}
