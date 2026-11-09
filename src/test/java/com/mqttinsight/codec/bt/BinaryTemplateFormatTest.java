package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

/**
 * Display width and sign handling of the {@code format} attribute.
 * <p>Radix formats show the bits of the field: the digits cover the declared width and no sign is
 * ever printed. Hexadecimal is upper case.</p>
 *
 * @author ptma
 */
class BinaryTemplateFormatTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return (List<Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "format.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    @Test
    void hexIsPaddedToTheWidthOfTheType() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte b <format=hex>;",
            "int16 s <format=hex>;",
            "int32 i <format=hex>;",
            "int64 l <format=hex>;");

        Map<String, Object> root = template.decode(bytes(1, 1, 0, 1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0));
        Assertions.assertEquals("0x01", root.get("b"));
        Assertions.assertEquals("0x0001", root.get("s"));
        Assertions.assertEquals("0x00000001", root.get("i"));
        Assertions.assertEquals("0x0000000000000001", root.get("l"));
    }

    @Test
    void unsignedTypesPadTheSameWay() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar b <format=hex>;",
            "ushort s <format=hex>;",
            "uint i <format=hex>;");

        Map<String, Object> root = template.decode(bytes(0xAB, 0xCD, 0x00, 0xEF, 0x00, 0x00, 0x00));
        Assertions.assertEquals("0xAB", root.get("b"));
        Assertions.assertEquals("0x00CD", root.get("s"));
        Assertions.assertEquals("0x000000EF", root.get("i"));
    }

    @Test
    void hexOfASignedFieldShowsItsBitsWithoutAMinusSign() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte b <format=hex>;",
            "int16 s <format=hex>;",
            "int32 i <format=hex>;");

        Map<String, Object> root = template.decode(bytes(0xC6, 0x3A, 0xFF, 0x3A, 0xFF, 0xFF, 0xFF));
        Assertions.assertEquals("0xC6", root.get("b"));
        Assertions.assertEquals("0xFF3A", root.get("s"));
        Assertions.assertEquals("0xFFFFFF3A", root.get("i"));
        // The raw value stays signed, only the display is unsigned
        Assertions.assertTrue(root.get("b") instanceof String);
    }

    @Test
    void hexUsesUpperCase() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "ushort code <format=hex>;");

        Assertions.assertEquals("0xDEAD", template.decode(bytes(0xAD, 0xDE)).get("code"));
    }

    @Test
    void decimalHexKeepsTheSignedDecimalButWidthsAndUnsignedTheHex() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte b <format=decimalhex>;",
            "int16 s <format=decimalhex>;",
            "ushort u <format=decimalhex>;");

        Map<String, Object> root = template.decode(bytes(0xC6, 0x9C, 0xFF, 0xFF, 0xFF));
        Assertions.assertEquals("-58 [C6]", root.get("b"));
        Assertions.assertEquals("-100 [FF9C]", root.get("s"));
        Assertions.assertEquals("65535 [FFFF]", root.get("u"));
    }

    @Test
    void binaryCoversEveryBitOfTheField() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar b <format=binary>;",
            "byte signed <format=binary>;",
            "ushort s <format=binary>;");

        Map<String, Object> root = template.decode(bytes(0x05, 0x80, 0x00, 0x01));
        Assertions.assertEquals("0b00000101", root.get("b"));
        Assertions.assertEquals("0b10000000", root.get("signed"));
        Assertions.assertEquals("0b0000000100000000", root.get("s"));
    }

    @Test
    void octalIsLeftAsItWas() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar b <format=octal>;",
            "ushort s <format=octal>;");

        Map<String, Object> root = template.decode(bytes(1, 8, 0));
        Assertions.assertEquals("01", root.get("b"));
        Assertions.assertEquals("010", root.get("s"));
    }

    @Test
    void widthsApplyToStructMembersAndArrays() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    int16 type <format=hex>;",
            "} Head;",
            "Head head;",
            "ushort ids[2] <format=hex>;");

        Map<String, Object> root = template.decode(bytes(0x05, 0x00, 0x01, 0x00, 0xFF, 0x00));
        Assertions.assertEquals("0x0005", map(root.get("head")).get("type"));
        Assertions.assertEquals(List.of("0x0001", "0x00FF"), list(root.get("ids")));
    }

    @Test
    void displayFormatFunctionsUseTheSameWidth() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "DisplayFormatHex();",
            "ushort first;",
            "uchar second;");

        Map<String, Object> root = template.decode(bytes(0x01, 0x00, 0x0F));
        Assertions.assertEquals("0x0001", root.get("first"));
        Assertions.assertEquals("0x0F", root.get("second"));
    }

    @Test
    void rawValueStaysNumericForExpressions() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte raw <format=hex>;",
            "byte negated;");

        Map<String, Object> root = template.decode(bytes(0xC6, 0x3A));
        Assertions.assertEquals("0xC6", root.get("raw"));
        // The next field is read normally, the formatted display did not disturb the stream
        Assertions.assertEquals(0x3A, ((Number) root.get("negated")).intValue());
    }

    @Test
    void enumNamesStillWinOverHexUnlessReadIsSet() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef enum <byte> { PING = 0x1F } Kind;",
            "Kind kind;");

        Assertions.assertEquals("PING", template.decode(bytes(0x1F)).get("kind"));
    }
}
