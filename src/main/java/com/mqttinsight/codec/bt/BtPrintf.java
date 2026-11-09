package com.mqttinsight.codec.bt;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * C style {@code printf} formatting, used by {@code SPrintf} and by the {@code read} attribute
 * formatters.
 * <p>Java's own {@link String#format(String, Object...)} covers most of the syntax, but templates
 * are written against C: they use length modifiers such as {@code %lg}, {@code %lu} or {@code %lld}
 * which Java rejects, and C's {@code %g} drops trailing zeros where Java keeps them. Both cases are
 * handled here, so {@code SPrintf(s, "%lg", 23.4500)} produces {@code 23.45} like 010 Editor does.</p>
 *
 * @author ptma
 */
final class BtPrintf {

    private BtPrintf() {
    }

    /**
     * Format a C style format string.
     *
     * @param format format string, may be {@code null}
     * @param args   arguments; missing ones are treated as zero or empty
     * @return the formatted text, never {@code null}
     */
    static String format(String format, Object... args) {
        if (format == null || format.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(format.length() + 16);
        int argIndex = 0;
        int i = 0;
        while (i < format.length()) {
            char c = format.charAt(i);
            if (c != '%') {
                out.append(c);
                i++;
                continue;
            }
            i++;
            if (i >= format.length()) {
                out.append('%');
                break;
            }
            if (format.charAt(i) == '%') {
                out.append('%');
                i++;
                continue;
            }
            int specStart = i;
            // flags
            StringBuilder flags = new StringBuilder();
            while (i < format.length() && "-+ 0#".indexOf(format.charAt(i)) >= 0) {
                flags.append(format.charAt(i++));
            }
            // width
            StringBuilder width = new StringBuilder();
            while (i < format.length() && Character.isDigit(format.charAt(i))) {
                width.append(format.charAt(i++));
            }
            // precision
            StringBuilder precision = new StringBuilder();
            if (i < format.length() && format.charAt(i) == '.') {
                precision.append(format.charAt(i++));
                while (i < format.length() && Character.isDigit(format.charAt(i))) {
                    precision.append(format.charAt(i++));
                }
            }
            // length modifiers: meaningless to Java, but they tell how wide the argument is
            StringBuilder length = new StringBuilder();
            while (i < format.length() && "hlLqjzt".indexOf(format.charAt(i)) >= 0) {
                length.append(format.charAt(i++));
            }
            if (i >= format.length()) {
                out.append(format, specStart, format.length());
                break;
            }
            char conversion = format.charAt(i++);
            Object arg = argIndex < args.length ? args[argIndex++] : null;
            out.append(convert(conversion, flags.toString(), width.toString(), precision.toString(),
                length.toString(), arg));
        }
        return out.toString();
    }

    private static String convert(char conversion, String flags, String width, String precision,
                                  String length, Object arg) {
        switch (conversion) {
            case 'd':
            case 'i':
                return integral(BtExpr.asLong(arg), flags, width, precision, 'd');
            case 'u':
                return unsigned(unsignedValue(BtExpr.asLong(arg), length), flags, width);
            case 'x':
            case 'X':
            case 'o':
                // Hex and octal are unsigned in C, so a negative int prints as its 32 bit form
                return integral(unsignedValue(BtExpr.asLong(arg), length), flags, width, precision, conversion);
            case 'c': {
                if (arg instanceof String text) {
                    return text.isEmpty() ? "" : pad(text.substring(0, 1), flags, width);
                }
                // A template character is one byte, matching how char[] fields are decoded
                char character = (char) (BtExpr.asLong(arg) & 0xFF);
                return String.format("%" + javaFlags(flags, "-") + width + "c", character);
            }
            case 'f':
            case 'F':
            case 'e':
            case 'E':
                return String.format("%" + javaFlags(flags, "-+ 0") + width + precision + conversion,
                    BtExpr.asDouble(arg));
            case 'g':
                return general(BtExpr.asDouble(arg), flags, width, precision, false);
            case 'G':
                return general(BtExpr.asDouble(arg), flags, width, precision, true);
            case 's':
                return string(arg, flags, width, precision);
            case 'p':
                return integral(BtExpr.asLong(arg), flags, width, precision, 'x');
            case 'b':
                return BtExpr.asLong(arg) != 0L ? "1" : "0";
            default:
                // Unknown conversion: keep the text as written so the output stays debuggable
                return "%" + flags + width + precision + conversion;
        }
    }

    /**
     * Value to print for an unsigned conversion.
     * <p>Template numbers travel as {@code long}, so {@code %u} of a negative {@code int} field has
     * to be narrowed to 32 bits the way C does; otherwise {@code -58} would print as
     * {@code 18446744073709551558}. An explicit {@code ll} keeps the full 64 bits, and values that
     * cannot be a 32 bit field are left alone as well.</p>
     */
    private static long unsignedValue(long value, String length) {
        if (length.startsWith("ll") || length.equals("L") || length.equals("q") || length.equals("j")) {
            return value;
        }
        if (length.equals("h")) {
            return value & 0xFFFFL;
        }
        if (length.equals("hh")) {
            return value & 0xFFL;
        }
        if (length.equals("l") || length.equals("z") || length.equals("t")) {
            return value;
        }
        if (value >= Integer.MIN_VALUE && value <= 0xFFFFFFFFL) {
            return value & 0xFFFFFFFFL;
        }
        return value;
    }

    /** {@code %d}, {@code %x} and friends, delegated to Java once the length modifier is gone. */
    private static String integral(long value, String flags, String width, String precision, char conversion) {
        String javaFlagText = javaFlags(flags, "-+ 0");
        String spec = "%" + javaFlagText + width + precision + conversion;
        return String.format(spec, value);
    }

    /** {@code %u}: Java has no unsigned conversion, so the digits are produced as an unsigned string. */
    private static String unsigned(long value, String flags, String width) {
        String digits = Long.toUnsignedString(value);
        String text = digits;
        if (width.isEmpty()) {
            return text;
        }
        try {
            int target = Integer.parseInt(width);
            if (text.length() >= target) {
                return text;
            }
            boolean leftAligned = flags.indexOf('-') >= 0;
            if (leftAligned) {
                StringBuilder sb = new StringBuilder(text);
                while (sb.length() < target) {
                    sb.append(' ');
                }
                return sb.toString();
            }
            char fill = flags.indexOf('0') >= 0 ? '0' : ' ';
            StringBuilder sb = new StringBuilder();
            while (sb.length() < target - text.length()) {
                sb.append(fill);
            }
            return sb + text;
        } catch (NumberFormatException e) {
            return text;
        }
    }

    private static String string(Object arg, String flags, String width, String precision) {
        String text = arg == null ? "" : String.valueOf(arg);
        if (precision.length() > 1) {
            try {
                int limit = Integer.parseInt(precision.substring(1));
                if (text.length() > limit) {
                    text = text.substring(0, limit);
                }
            } catch (NumberFormatException e) {
                // keep the full text
            }
        }
        return String.format("%" + javaFlags(flags, "-") + width + "s", text);
    }

    /**
     * C's {@code %g}: round to the requested number of significant digits and drop the trailing
     * zeros that Java would keep. Exponents below -4 or at or above the precision switch to
     * scientific notation, exactly like C.
     */
    private static String general(double value, String flags, String width, String precision, boolean upper) {
        if (Double.isNaN(value)) {
            return pad(upper ? "NAN" : "nan", flags, width);
        }
        if (Double.isInfinite(value)) {
            String text = value > 0 ? (upper ? "INF" : "inf") : (upper ? "-INF" : "-inf");
            return pad(text, flags, width);
        }
        int digits = 6;
        if (precision.length() > 1) {
            try {
                digits = Integer.parseInt(precision.substring(1));
            } catch (NumberFormatException e) {
                digits = 6;
            }
        }
        if (digits <= 0) {
            digits = 1;
        }
        BigDecimal rounded = BigDecimal.valueOf(value).round(new MathContext(digits, RoundingMode.HALF_UP));
        double magnitude = Math.abs(value);
        String text;
        if (magnitude != 0d && (magnitude < 1e-4 || magnitude >= Math.pow(10, digits))) {
            text = scientific(rounded, digits - 1, upper);
        } else {
            text = rounded.stripTrailingZeros().toPlainString();
        }
        if (text.startsWith("-0") && !text.contains("e") && !text.contains("E")
            && rounded.compareTo(BigDecimal.ZERO) == 0) {
            // -0.0000 must not print a sign that the value does not have
            text = text.substring(1);
        }
        return pad(text, flags, width);
    }

    private static String scientific(BigDecimal value, int decimals, boolean upper) {
        String text = String.format("%." + Math.max(decimals, 0) + "e", value.doubleValue());
        int e = text.indexOf('e');
        if (e < 0) {
            return text;
        }
        String mantissa = text.substring(0, e);
        if (mantissa.contains(".")) {
            mantissa = mantissa.replaceAll("0+$", "");
            if (mantissa.endsWith(".")) {
                mantissa = mantissa.substring(0, mantissa.length() - 1);
            }
        }
        String exponent = text.substring(e + 1);
        return mantissa + (upper ? "E" : "e") + exponent;
    }

    /** Apply width and left alignment to text that Java cannot format with a conversion of its own. */
    private static String pad(String text, String flags, String width) {
        if (width.isEmpty()) {
            return text;
        }
        try {
            int target = Integer.parseInt(width);
            if (text.length() >= target) {
                return text;
            }
            boolean leftAligned = flags.indexOf('-') >= 0;
            StringBuilder sb = new StringBuilder();
            if (leftAligned) {
                sb.append(text);
                while (sb.length() < target) {
                    sb.append(' ');
                }
                return sb.toString();
            }
            char fill = flags.indexOf('0') >= 0 ? '0' : ' ';
            if (fill == '0' && !text.isEmpty() && (text.charAt(0) == '-' || text.charAt(0) == '+')) {
                sb.append(text.charAt(0));
                while (sb.length() < target - text.length() + 1) {
                    sb.append('0');
                }
                sb.append(text.substring(1));
                return sb.toString();
            }
            while (sb.length() < target - text.length()) {
                sb.append(fill);
            }
            return sb + text;
        } catch (NumberFormatException e) {
            return text;
        }
    }

    /**
     * Keep only the flags Java accepts for a conversion; {@code #} is rejected by Java for
     * {@code %d} and {@code %c} while C simply ignores it there.
     */
    private static String javaFlags(String flags, String supported) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < flags.length(); i++) {
            char c = flags.charAt(i);
            if (supported.indexOf(c) >= 0) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
