package com.mqttinsight.codec.bt;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The {@code <...>} attribute list that may follow a variable declaration, for example
 * <pre>{@code
 * ushort version <name="version", format=hex, comment="Firmware version">;
 * }</pre>
 * <p>Only the attributes that influence a decode are interpreted: {@code name} renames the field in
 * the output, {@code format} controls how a number is rendered, {@code hidden} drops the field from
 * the output, {@code pos} / {@code localpos} read the field from an explicit offset and
 * {@code read} names a template function that renders the value. Everything else is parsed and kept
 * so the template remains valid, but it has no effect because there is no UI to colour or comment
 * fields in this decoder.</p>
 *
 * @author ptma
 */
final class BtAttributes {

    static final BtAttributes EMPTY = new BtAttributes();

    /** Raw attribute values keyed by lower case attribute name. */
    private final Map<String, String> values = new LinkedHashMap<>();
    /** Expressions for the attributes that accept {@code <function>} or {@code (<expression>)}. */
    private final Map<String, BtExpr> expressions = new LinkedHashMap<>();

    void put(String key, String value) {
        values.put(key.toLowerCase(), value);
    }

    void putExpression(String key, BtExpr expression) {
        expressions.put(key.toLowerCase(), expression);
    }

    String get(String key) {
        return values.get(key.toLowerCase());
    }

    BtExpr getExpression(String key) {
        return expressions.get(key.toLowerCase());
    }

    boolean isEmpty() {
        return values.isEmpty() && expressions.isEmpty();
    }

    /** Field alias from {@code name="..."}, {@code null} when the declared name should be used. */
    String alias() {
        String name = values.get("name");
        if (name == null) {
            return null;
        }
        name = unquote(name).trim();
        return name.isEmpty() ? null : name;
    }

    /** Display format from {@code format=hex}, never {@code null}. */
    BtFormat format() {
        return BtFormat.of(values.get("format"));
    }

    /**
     * Function that renders the field for display, from {@code read=<function>}, or {@code null}
     * when the field has no reader. Both {@code read=DivideBy100} and {@code read=DivideBy100()}
     * are accepted, the latter because some templates write the call form.
     */
    String readFunction() {
        String value = values.get("read");
        if (value == null) {
            return null;
        }
        value = unquote(value).trim();
        if (value.endsWith(")")) {
            int open = value.indexOf('(');
            if (open > 0) {
                value = value.substring(0, open).trim();
            }
        }
        return value.isEmpty() ? null : value;
    }

    /**
     * Whether the field must be marked as hidden in the output, either statically with
     * {@code hidden=true} or through an expression.
     */
    boolean hidden(BtRuntime runtime) {
        BtExpr expression = expressions.get("hidden");
        if (expression != null) {
            return BtExpr.truthy(expression.eval(runtime));
        }
        String value = values.get("hidden");
        return value != null && "true".equalsIgnoreCase(unquote(value).trim());
    }

    /**
     * Absolute offset for {@code pos=<n>}, or {@code null}. Reading from an explicit position leaves
     * the file cursor where it was, exactly like the 010 Editor {@code pos} attribute.
     */
    Long absolutePosition(BtRuntime runtime) {
        return positionOf("pos", runtime, null);
    }

    /** Offset relative to the enclosing struct for {@code localpos=<n>}, or {@code null}. */
    Long localPosition(BtRuntime runtime) {
        return positionOf("localpos", runtime, runtime.currentStructBase());
    }

    private Long positionOf(String key, BtRuntime runtime, Integer base) {
        BtExpr expression = expressions.get(key);
        if (expression != null) {
            long value = expression.evalLong(runtime);
            return base == null ? value : value + base;
        }
        String value = values.get(key);
        if (value == null) {
            return null;
        }
        try {
            long parsed = parseNumber(unquote(value).trim());
            return base == null ? parsed : parsed + base;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long parseNumber(String text) {
        String value = text.replace("_", "");
        boolean negative = value.startsWith("-");
        if (negative) {
            value = value.substring(1);
        }
        long parsed;
        if (value.startsWith("0x") || value.startsWith("0X")) {
            parsed = Long.parseUnsignedLong(value.substring(2), 16);
        } else if (value.startsWith("0b") || value.startsWith("0B")) {
            parsed = Long.parseUnsignedLong(value.substring(2), 2);
        } else if (value.length() > 1 && value.startsWith("0")) {
            parsed = Long.parseLong(value, 8);
        } else {
            parsed = Long.parseLong(value);
        }
        return negative ? -parsed : parsed;
    }

    static String unquote(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.length() >= 2) {
            char first = trimmed.charAt(0);
            char last = trimmed.charAt(trimmed.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return trimmed.substring(1, trimmed.length() - 1);
            }
        }
        return trimmed;
    }

    @Override
    public String toString() {
        return values.toString();
    }
}
