package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

/**
 * Enum decoding: a value is rendered by the name of the constant that matches it, which requires
 * hexadecimal literals to keep every digit and the comparison to run at the width of the base type.
 *
 * @author ptma
 */
class BinaryTemplateEnumTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "enum.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    @Test
    void resolvesConstantsWhoseHexValueEndsWithF() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef enum <byte>",
            "{",
            "    INFO = 0x01,",
            "    LAST_WILL = 0x1E,",
            "    PING = 0x1F",
            "} MessageType;",
            "MessageType messageType;");

        // 0x1F must stay 31: the trailing "F" is a hex digit, not a float suffix
        Assertions.assertEquals("INFO", template.decode(bytes(0x01)).get("messageType"));
        Assertions.assertEquals("LAST_WILL", template.decode(bytes(0x1E)).get("messageType"));
        Assertions.assertEquals("PING", template.decode(bytes(0x1F)).get("messageType"));
    }

    @Test
    void keepsUndeclaredValuesNumeric() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef enum <byte> {",
            "    INFO = 0x01,",
            "    PING = 0x1F",
            "} MessageType;",
            "MessageType messageType;");

        Assertions.assertEquals(0x42L, template.decode(bytes(0x42)).get("messageType"));
    }

    @Test
    void matchesSignedBaseTypeAgainstUnsignedConstants() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef enum <byte> {",
            "    DISCONNECT = 0xE0,",
            "    RESERVED = 0xFF",
            "} MessageType;",
            "MessageType messageType;");

        // A signed byte read yields -32 / -1, the constants are written as 0xE0 / 0xFF
        Assertions.assertEquals("DISCONNECT", template.decode(bytes(0xE0)).get("messageType"));
        Assertions.assertEquals("RESERVED", template.decode(bytes(0xFF)).get("messageType"));
    }

    @Test
    void matchesWideBaseType() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef enum <ushort> {",
            "    SHORT_MAX = 0xFFFF,",
            "    HIGH = 0x800F",
            "} Wide;",
            "Wide wide;");

        Assertions.assertEquals("HIGH", template.decode(bytes(0x0F, 0x80)).get("wide"));
        Assertions.assertEquals("SHORT_MAX", template.decode(bytes(0xFF, 0xFF)).get("wide"));
    }

    @Test
    void keepsHexLiteralEndingWithFAsArrayDimension() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar header[0x0F];",
            "ushort tail;");

        int[] raw = new int[0x0F + 2];
        raw[0x0F] = 0x22;
        raw[0x10] = 0x11;
        Map<String, Object> root = template.decode(bytes(raw));
        Assertions.assertEquals(0x0F, ((List<?>) root.get("header")).size());
        Assertions.assertEquals(0x1122L, root.get("tail"));
    }

    @Test
    void keepsHexLiteralEndingWithFInArithmeticAndSuffixes() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uint value;",
            "if (value == 0x1FUL) {",
            "    uchar matched;",
            "}");

        Map<String, Object> root = template.decode(bytes(0x1F, 0, 0, 0, 7));
        Assertions.assertEquals(7L, root.get("matched"));
    }

    @Test
    void comparesHexConstantsInConditions() {
        BinaryTemplate template = template(
            "#define VERSION 0x021F",
            "#if VERSION >= 0x0200",
            "LittleEndian();",
            "uchar modern;",
            "#else",
            "LittleEndian();",
            "uchar legacy;",
            "#endif");

        Map<String, Object> root = template.decode(bytes(5));
        Assertions.assertEquals(5L, root.get("modern"));
        Assertions.assertFalse(root.containsKey("legacy"));
    }
}
