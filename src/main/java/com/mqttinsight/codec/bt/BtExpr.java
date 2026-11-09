package com.mqttinsight.codec.bt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Expression node of a binary template. Expressions are evaluated against a {@link BtRuntime}
 * which resolves identifiers from the frame stack and reads numbers as {@link Long} or
 * {@link Double}, strings as {@link String}, arrays as {@link List} and structs as {@link Map}.
 *
 * @author ptma
 */
abstract class BtExpr {

    abstract Object eval(BtRuntime rt);

    /**
     * Declared type of this operand when it reads a template variable, {@code null} when the
     * operand has no type (a literal, a function call, a member of an unknown struct).
     * <p>Comparisons use it so that both sides are evaluated with the width and signedness of the
     * field they are tested against.</p>
     */
    BtType declaredType(BtRuntime rt) {
        return null;
    }

    long evalLong(BtRuntime rt) {
        return asLong(eval(rt));
    }

    double evalDouble(BtRuntime rt) {
        return asDouble(eval(rt));
    }

    static long asLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof Boolean) {
            return (Boolean) value ? 1L : 0L;
        }
        if (value instanceof String) {
            try {
                return Long.parseLong(((String) value).trim());
            } catch (NumberFormatException e) {
                return 0L;
            }
        }
        return 0L;
    }

    static double asDouble(Object value) {
        if (value == null) {
            return 0d;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof Boolean) {
            return (Boolean) value ? 1d : 0d;
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble(((String) value).trim());
            } catch (NumberFormatException e) {
                return 0d;
            }
        }
        return 0d;
    }

    static boolean truthy(Object value) {
        if (value instanceof Double) {
            return (Double) value != 0d;
        }
        if (value instanceof String) {
            return !((String) value).isEmpty();
        }
        return asLong(value) != 0L;
    }

    // ------------------------------------------------------------------
    // Literals and references
    // ------------------------------------------------------------------

    static final class Literal extends BtExpr {

        private final Object value;

        Literal(Object value) {
            this.value = value;
        }

        @Override
        Object eval(BtRuntime rt) {
            return value;
        }
    }

    /** Plain identifier: a local variable, a template variable, a struct member or an enum constant. */
    static final class Ident extends BtExpr {

        final String name;
        final int line;

        Ident(String name, int line) {
            this.name = name;
            this.line = line;
        }

        @Override
        Object eval(BtRuntime rt) {
            return rt.resolve(name);
        }

        @Override
        BtType declaredType(BtRuntime rt) {
            return rt.declaredType(name);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** {@code base.member} access on a struct value or on a named struct frame. */
    static final class Member extends BtExpr {

        private final BtExpr base;
        private final String name;

        Member(BtExpr base, String name) {
            this.base = base;
            this.name = name;
        }

        @Override
        Object eval(BtRuntime rt) {
            Object value = base.eval(rt);
            if (value instanceof BtStructValue) {
                // Expressions need the numeric value even when the result tree shows a name
                return ((BtStructValue) value).rawMember(name);
            }
            if (value instanceof Map) {
                return ((Map<?, ?>) value).get(name);
            }
            return null;
        }

        @Override
        BtType declaredType(BtRuntime rt) {
            Object value = base.eval(rt);
            return value instanceof BtStructValue ? ((BtStructValue) value).typeOf(name) : null;
        }
    }

    /** {@code base[index]} array access. */
    static final class Index extends BtExpr {

        private final BtExpr base;
        private final BtExpr index;

        Index(BtExpr base, BtExpr index) {
            this.base = base;
            this.index = index;
        }

        @Override
        Object eval(BtRuntime rt) {
            Object value;
            if (base instanceof Ident) {
                // Duplicate arrays expose every declaration through the same identifier
                List<Object> duplicates = rt.resolveDuplicates(((Ident) base).name);
                value = duplicates != null ? duplicates : base.eval(rt);
            } else {
                value = base.eval(rt);
            }
            if (value instanceof List<?> list) {
                int i = (int) index.evalLong(rt);
                if (i < 0 || i >= list.size()) {
                    return null;
                }
                return list.get(i);
            }
            if (value instanceof String s) {
                int i = (int) index.evalLong(rt);
                return i >= 0 && i < s.length() ? (long) s.charAt(i) : 0L;
            }
            return null;
        }

        /** Array elements share the declared element type of the array variable. */
        @Override
        BtType declaredType(BtRuntime rt) {
            return base.declaredType(rt);
        }
    }

    // ------------------------------------------------------------------
    // Operators
    // ------------------------------------------------------------------

    static final class Unary extends BtExpr {

        private final String op;
        private final BtExpr operand;

        Unary(String op, BtExpr operand) {
            this.op = op;
            this.operand = operand;
        }

        @Override
        Object eval(BtRuntime rt) {
            switch (op) {
                case "!":
                    return truthy(operand.eval(rt)) ? 0L : 1L;
                case "-": {
                    Object v = operand.eval(rt);
                    if (v instanceof Double) {
                        return -(Double) v;
                    }
                    return -asLong(v);
                }
                case "+":
                    return operand.eval(rt);
                case "~":
                    return ~operand.evalLong(rt);
                default:
                    throw new BtParseException("Unsupported unary operator " + op);
            }
        }
    }

    static final class Binary extends BtExpr {

        private final String op;
        private final BtExpr left;
        private final BtExpr right;
        private final int line;

        Binary(String op, BtExpr left, BtExpr right, int line) {
            this.op = op;
            this.left = left;
            this.right = right;
            this.line = line;
        }

        @Override
        Object eval(BtRuntime rt) {
            switch (op) {
                case "&&":
                    return truthy(left.eval(rt)) && truthy(right.eval(rt)) ? 1L : 0L;
                case "||":
                    return truthy(left.eval(rt)) || truthy(right.eval(rt)) ? 1L : 0L;
                default:
                    break;
            }
            Object l = left.eval(rt);
            Object r = right.eval(rt);
            switch (op) {
                case "+":
                    if (l instanceof String || r instanceof String) {
                        return String.valueOf(l) + r;
                    }
                    break;
                case "==":
                    return compare(l, r, rt) == 0 ? 1L : 0L;
                case "!=":
                    return compare(l, r, rt) != 0 ? 1L : 0L;
                case "<":
                    return compare(l, r, rt) < 0 ? 1L : 0L;
                case ">":
                    return compare(l, r, rt) > 0 ? 1L : 0L;
                case "<=":
                    return compare(l, r, rt) <= 0 ? 1L : 0L;
                case ">=":
                    return compare(l, r, rt) >= 0 ? 1L : 0L;
                default:
                    break;
            }
            if (l instanceof Double || r instanceof Double) {
                double a = asDouble(l);
                double b = asDouble(r);
                switch (op) {
                    case "+":
                        return a + b;
                    case "-":
                        return a - b;
                    case "*":
                        return a * b;
                    case "/":
                        if (b == 0d) {
                            throw BtParseException.at(line, "Division by zero");
                        }
                        return a / b;
                    case "%":
                        if (b == 0d) {
                            throw BtParseException.at(line, "Division by zero");
                        }
                        return a % b;
                    default:
                        break;
                }
            }
            long a = asLong(l);
            long b = asLong(r);
            return switch (op) {
                case "+" -> a + b;
                case "-" -> a - b;
                case "*" -> a * b;
                case "/" -> {
                    if (b == 0L) {
                        throw BtParseException.at(line, "Division by zero");
                    }
                    yield a / b;
                }
                case "%" -> {
                    if (b == 0L) {
                        throw BtParseException.at(line, "Division by zero");
                    }
                    yield a % b;
                }
                case "<<" -> a << b;
                case ">>" -> a >> b;
                case "&" -> a & b;
                case "|" -> a | b;
                case "^" -> a ^ b;
                default -> throw BtParseException.at(line, "Unsupported operator " + op);
            };
        }

        private int compare(Object l, Object r, BtRuntime rt) {
            if (l instanceof String && r instanceof String) {
                return ((String) l).compareTo((String) r);
            }
            if (l instanceof Double || r instanceof Double) {
                return Double.compare(asDouble(l), asDouble(r));
            }
            long a = asLong(l);
            long b = asLong(r);
            BtType type = comparisonType(rt);
            if (type != null) {
                // Both sides are read through the field's type, so a signed byte holding 0xC6
                // (-58) matches the literal 0xC6 instead of being compared with 198
                a = type.coerce(a);
                b = type.coerce(b);
            }
            return Long.compare(a, b);
        }

        /**
         * Type the comparison is performed with. An operand that declares an integer type dictates
         * both signedness and minimum width; when both sides are template variables the wider type
         * sets the width and a signed side makes the whole comparison signed.
         */
        private BtType comparisonType(BtRuntime rt) {
            return BtType.comparisonType(integerType(left, rt), integerType(right, rt));
        }

        private static BtType integerType(BtExpr operand, BtRuntime rt) {
            BtType type = operand.declaredType(rt);
            return type != null && type.isInteger() ? type : null;
        }
    }

    static final class Conditional extends BtExpr {

        private final BtExpr condition;
        private final BtExpr whenTrue;
        private final BtExpr whenFalse;

        Conditional(BtExpr condition, BtExpr whenTrue, BtExpr whenFalse) {
            this.condition = condition;
            this.whenTrue = whenTrue;
            this.whenFalse = whenFalse;
        }

        @Override
        Object eval(BtRuntime rt) {
            return truthy(condition.eval(rt)) ? whenTrue.eval(rt) : whenFalse.eval(rt);
        }
    }

    /** {@code base++}, {@code base--}, and prefix forms are represented as {@link Unary}/{@link Binary} where possible. */
    static final class IncDec extends BtExpr {

        private final BtExpr target;
        private final String op;
        private final boolean prefix;
        private final int line;

        IncDec(BtExpr target, String op, boolean prefix, int line) {
            this.target = target;
            this.op = op;
            this.prefix = prefix;
            this.line = line;
        }

        @Override
        Object eval(BtRuntime rt) {
            if (!(target instanceof Ident)) {
                throw BtParseException.at(line, "++/-- requires a variable");
            }
            String name = ((Ident) target).name;
            long current = asLong(rt.resolve(name));
            long updated = op.equals("++") ? current + 1 : current - 1;
            rt.assign(name, updated);
            return prefix ? updated : current;
        }
    }

    /** Assignment expression, only meaningful for {@code local} variables. */
    static final class Assign extends BtExpr {

        private final BtExpr target;
        private final String op;
        private final BtExpr value;
        private final int line;

        Assign(BtExpr target, String op, BtExpr value, int line) {
            this.target = target;
            this.op = op;
            this.value = value;
            this.line = line;
        }

        @Override
        Object eval(BtRuntime rt) {
            if (!(target instanceof Ident)) {
                throw BtParseException.at(line, "Assignment requires a variable");
            }
            String name = ((Ident) target).name;
            Object rhs = value.eval(rt);
            Object assigned;
            if ("=".equals(op)) {
                assigned = rhs;
            } else {
                String arithmeticOp = op.substring(0, op.length() - 1);
                Object current = rt.resolve(name);
                assigned = new Binary(arithmeticOp, new Literal(current), new Literal(rhs), line).eval(rt);
            }
            rt.assign(name, assigned);
            return assigned;
        }
    }

    static final class Cast extends BtExpr {

        private final BtType type;
        private final BtExpr operand;

        Cast(BtType type, BtExpr operand) {
            this.type = type;
            this.operand = operand;
        }

        @Override
        Object eval(BtRuntime rt) {
            Object value = operand.eval(rt);
            if (type.isFloatingPoint()) {
                return asDouble(value);
            }
            // A cast truncates and sign extends, so (byte)0xC6 is -58 just like the field is
            return type.coerce(asLong(value));
        }

        @Override
        BtType declaredType(BtRuntime rt) {
            return type;
        }
    }

    /** Built-in or user defined function call. */
    static final class Call extends BtExpr {

        private final String name;
        private final List<BtExpr> args;
        private final int line;

        Call(String name, List<BtExpr> args, int line) {
            this.name = name;
            this.args = args;
            this.line = line;
        }

        String name() {
            return name;
        }

        int line() {
            return line;
        }

        @Override
        Object eval(BtRuntime rt) {
            // SPrintf writes into the variable passed as its first argument, so the arguments must
            // stay unevaluated until the runtime has picked the destination out of them
            if ("SPrintf".equals(name)) {
                return rt.sprintf(args, line);
            }
            List<Object> values = new ArrayList<>(args.size());
            for (BtExpr arg : args) {
                values.add(arg.eval(rt));
            }
            return rt.call(name, values, line);
        }
    }
}
