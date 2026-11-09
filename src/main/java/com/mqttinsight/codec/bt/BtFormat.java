package com.mqttinsight.codec.bt;

import java.util.Locale;

/**
 * Display format requested by a {@code <format=...>} variable attribute.
 * <p>Only the presentation of a value is affected, the decoded number is unchanged. This mirrors the
 * 010 Editor formats documented for the {@code format} attribute.</p>
 * <p>Hexadecimal, decimal-hexadecimal and binary never print a sign: the digits come from the bits
 * of the field, so a {@code byte} holding {@code 0xC6} is displayed as {@code 0xC6} and never as
 * {@code -0x3A}. Digits are padded to the width of the declared type — {@code 0x01} for a byte,
 * {@code 0x0001} for an int16 — and hexadecimal is written in upper case. The decimal half of
 * {@code decimalhex} keeps the signed reading of the field, because it is a plain number. Octal
 * keeps the plain signed rendering as well.</p>
 *
 * @author ptma
 */
enum BtFormat {

    /** Default, plain number. */
    DEFAULT,
    /** {@code <format=hex>}, upper case hexadecimal padded to the field width. */
    HEX,
    /** {@code <format=octal>}. */
    OCTAL,
    /** {@code <format=binary>}. */
    BINARY,
    /** {@code <format=decimal>}, the explicit form of the default. */
    DECIMAL,
    /** {@code <format=decimalhex>}, decimal followed by the hexadecimal form in brackets. */
    DECIMAL_HEX;

    static BtFormat of(String name) {
        if (name == null) {
            return DEFAULT;
        }
        return switch (name.trim().toLowerCase()) {
            case "hex" -> HEX;
            case "octal" -> OCTAL;
            case "binary" -> BINARY;
            case "decimal" -> DECIMAL;
            case "decimalhex" -> DECIMAL_HEX;
            default -> DEFAULT;
        };
    }

    /**
     * Format an integral value for display.
     *
     * @param value    the decoded number, possibly sign extended by the reader
     * @param byteSize width of the declared type in bytes, {@code 0} when unknown
     * @return the textual representation, or {@code null} when this format does not apply
     */
    String format(long value, int byteSize) {
        int size = Math.max(byteSize, 0);
        long bits = unsigned(value, size);
        switch (this) {
            case HEX:
                return hex(bits, size);
            case OCTAL:
                // Octal keeps its sign: it is a plain radix prefix here, not a bit pattern
                return value < 0 ? "-0" + Long.toOctalString(-value) : "0" + Long.toOctalString(value);
            case BINARY:
                return "0b" + padded(Long.toBinaryString(bits), size * 8);
            case DECIMAL_HEX:
                // The decimal half keeps the signed reading of the field, the hex half shows its bits
                return value + " [" + hex(bits, size) + "]";
            default:
                return null;
        }
    }

    boolean isPlainNumber() {
        return this == DEFAULT || this == DECIMAL;
    }

    /** Hexadecimal digits padded to the width of the field, in upper case. */
    private static String hex(long value, int size) {
        return padded(Long.toHexString(value).toUpperCase(Locale.ROOT), size * 2);
    }

    /**
     * Reinterpret the value in the width of the field, so a negative reading such as {@code -58}
     * from a {@code byte} becomes {@code 0xC6} again instead of growing into {@code 0xFFFFFFC6}.
     */
    private static long unsigned(long value, int size) {
        if (size <= 0 || size >= Long.BYTES) {
            return value;
        }
        return value & ((1L << (size * 8)) - 1);
    }

    private static String padded(String digits, int width) {
        if (width <= digits.length()) {
            return digits;
        }
        return "0".repeat(width - digits.length()) + digits;
    }
}
