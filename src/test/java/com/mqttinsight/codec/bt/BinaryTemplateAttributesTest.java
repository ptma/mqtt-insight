package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

/**
 * Out-of-order parsing with {@code FSeek} / {@code FTell} / {@code FSkip} plus the {@code name} and
 * {@code format} variable attributes.
 *
 * @author ptma
 */
class BinaryTemplateAttributesTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return (List<Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "attributes.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Out of order reading
    // ------------------------------------------------------------------

    @Test
    void readsTailBeforeHeadWithFSeek() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "FSeek(8);",
            "uint tail;",
            "FSeek(0);",
            "uint head;");

        Map<String, Object> root = template.decode(bytes(
            0x01, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x02, 0x00, 0x00, 0x00));

        Assertions.assertEquals(2L, root.get("tail"));
        Assertions.assertEquals(1L, root.get("head"));
    }

    @Test
    void savesAndRestoresCursorWithFTell() {
        // The common idiom: remember the position, read a trailer, jump back, continue
        BinaryTemplate template = template(
            "LittleEndian();",
            "ushort len;",
            "local int64 here = FTell();",
            "FSeek(FileSize() - 2);",
            "ushort crc;",
            "FSeek(here);",
            "char body[2];");

        Map<String, Object> root = template.decode(bytes(0x02, 0x00, 'A', 'B', 0x34, 0x12));
        Assertions.assertEquals(2L, root.get("len"));
        Assertions.assertEquals(0x1234L, root.get("crc"));
        Assertions.assertEquals("AB", root.get("body"));
    }

    @Test
    void skipsForwardsAndBackwardsWithFSkip() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar first;",
            "FSkip(2);",
            "uchar fourth;",
            "FSkip(-3);",
            "uchar second;");

        Map<String, Object> root = template.decode(bytes(1, 2, 3, 4));
        Assertions.assertEquals(1L, root.get("first"));
        Assertions.assertEquals(4L, root.get("fourth"));
        Assertions.assertEquals(2L, root.get("second"));
    }

    @Test
    void readsFromExplicitOffsetWithoutMovingTheCursor() {
        // pos=N behaves like FSeek(N) ... FSeek(previous position)
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar a;",
            "uint magic <pos=8>;",
            "uchar b;");

        byte[] payload = bytes(1, 2, 3, 4, 5, 6, 7, 8, 0xEF, 0xBE, 0xAD, 0xDE, 9);
        Map<String, Object> root = template.decode(payload);
        Assertions.assertEquals(1L, root.get("a"));
        Assertions.assertEquals(0xDEADBEEFL, root.get("magic"));
        // The cursor did not move, so b is the second byte of the payload
        Assertions.assertEquals(2L, root.get("b"));
    }

    @Test
    void localPositionIsRelativeToTheEnclosingStruct() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "FSeek(4);",
            "typedef struct {",
            "    uchar a;",
            "    uchar magic <localpos=2>;",
            "    uchar b;",
            "} S;",
            "S s;");

        byte[] payload = bytes(9, 9, 9, 9, 1, 2, 3, 4, 5, 6);
        Map<String, Object> s = map(template.decode(payload).get("s"));
        Assertions.assertEquals(1L, s.get("a"));
        // localpos=2 resolves to the struct base (4) plus 2
        Assertions.assertEquals(3L, s.get("magic"));
        Assertions.assertEquals(2L, s.get("b"));
    }

    // ------------------------------------------------------------------
    // name attribute
    // ------------------------------------------------------------------

    @Test
    void nameAttributeRenamesTheOutputField() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "ushort _v <name=\"version\">;",
            "uchar flags;");

        Map<String, Object> root = template.decode(bytes(0x34, 0x12, 0xFF));
        Assertions.assertTrue(root.containsKey("version"));
        Assertions.assertFalse(root.containsKey("_v"));
        Assertions.assertEquals(0x1234L, root.get("version"));
        Assertions.assertEquals(0xFFL, root.get("flags"));
    }

    @Test
    void aliasDoesNotAffectExpressionsThatUseTheDeclaredName() {
        // Arrays sized by an aliased field must still resolve the original identifier
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar count <name=\"itemCount\">;",
            "uchar items[count];");

        Map<String, Object> root = template.decode(bytes(2, 10, 20));
        Assertions.assertEquals(2L, root.get("itemCount"));
        Assertions.assertEquals(List.of(10L, 20L), root.get("items"));
    }

    @Test
    void aliasWorksInsideStructs() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    ushort _ver <name=\"version\", format=hex>;",
            "    uchar _crc <name=\"crc\", format=hex, comment=\"checksum\">;",
            "} Head;",
            "Head head;");

        Map<String, Object> head = map(template.decode(bytes(0x02, 0x01, 0xAB)).get("head"));
        // Sixteen bit field keeps four digits, the byte keeps two
        Assertions.assertEquals("0x0102", head.get("version"));
        Assertions.assertEquals("0xAB", head.get("crc"));
    }

    // ------------------------------------------------------------------
    // format attribute
    // ------------------------------------------------------------------

    @Test
    void formatHexRendersIntegersAsHexadecimal() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uint version <format=hex>;",
            "uint plain;");

        Map<String, Object> root = template.decode(bytes(0x02, 0x01, 0x00, 0x00, 0x0A, 0x00, 0x00, 0x00));
        Assertions.assertEquals("0x00000102", root.get("version"));
        // Fields without the attribute keep the numeric form
        Assertions.assertEquals(10L, root.get("plain"));
    }

    @Test
    void supportsEveryDocumentedFormat() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar h <format=hex>;",
            "uchar o <format=octal>;",
            "uchar b <format=binary>;",
            "uchar d <format=decimal>;",
            "uchar dh <format=decimalhex>;");

        Map<String, Object> root = template.decode(bytes(0xFF, 8, 5, 42, 255));
        Assertions.assertEquals("0xFF", root.get("h"));
        Assertions.assertEquals("010", root.get("o"));
        Assertions.assertEquals("0b00000101", root.get("b"));
        Assertions.assertEquals(42L, root.get("d"));
        Assertions.assertEquals("255 (0xFF)", root.get("dh"));
    }

    @Test
    void formatAppliesToEachArrayElement() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar len;",
            "ushort ids[len] <format=hex>;");

        List<Object> ids = list(template.decode(bytes(2, 0x01, 0x00, 0xFF, 0x00)).get("ids"));
        Assertions.assertEquals(List.of("0x0001", "0x00FF"), ids);
    }

    @Test
    void formatKeepsTheNumericValueForExpressions() {
        // The display is hex text, but arithmetic must still see the number
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar raw <format=hex>;",
            "uchar doubled;");

        Map<String, Object> root = template.decode(bytes(5, 10));
        Assertions.assertEquals("0x05", root.get("raw"));
        Assertions.assertEquals(10L, root.get("doubled"));
    }

    // ------------------------------------------------------------------
    // hidden attribute
    // ------------------------------------------------------------------

    @Test
    void hiddenFieldIsOmittedButStillUsable() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uint secret <hidden=true>;",
            "uchar count;",
            "uchar items[count];");

        // count is derived from the payload, the hidden field must not break the array size
        Map<String, Object> root = template.decode(bytes(5, 0, 0, 0, 2, 7, 8));
        Assertions.assertFalse(root.containsKey("secret"));
        Assertions.assertEquals(2L, root.get("count"));
        Assertions.assertEquals(List.of(7L, 8L), root.get("items"));
    }
}
