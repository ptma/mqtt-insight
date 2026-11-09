package com.mqttinsight.codec.bt;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Definition of an {@code enum} declared in a template. Constants keep their declaration order so
 * a numeric value can be mapped back to its symbolic name when reporting results.
 *
 * @author ptma
 */
final class BtEnumDef {

    final String name;
    final BtType baseType;
    final Map<String, Long> constants = new LinkedHashMap<>();

    BtEnumDef(String name, BtType baseType) {
        this.name = name;
        this.baseType = baseType;
    }

    /**
     * Resolve a raw value to its constant name.
     * <p>Both sides are compared at the width of the base type, because the value is read through
     * that type: an {@code enum <byte>} holding {@code 0xFF} arrives as {@code -1}, while the
     * constant is written as {@code 0xFF}. Without the truncation such a member would never match
     * and the decoder would fall back to the plain number.</p>
     *
     * @param value raw value read from the payload
     * @return the matching constant name, or {@code null} when the value is not declared
     */
    String symbolicName(long value) {
        long normalized = truncate(value);
        for (Map.Entry<String, Long> entry : constants.entrySet()) {
            if (truncate(entry.getValue()) == normalized) {
                return entry.getKey();
            }
        }
        return null;
    }

    /** Keep only the bits that the underlying type can hold, so signed and unsigned agree. */
    private long truncate(long value) {
        int bits = baseType == null ? 0 : baseType.size * 8;
        if (bits <= 0 || bits >= 64) {
            return value;
        }
        return value & ((1L << bits) - 1);
    }

    @Override
    public String toString() {
        return "enum " + name;
    }
}
