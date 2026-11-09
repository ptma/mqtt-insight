package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

/**
 * Endianness handling: the default is taken from the template prologue, and a single template may
 * switch byte order any number of times while being interpreted line by line.
 *
 * @author ptma
 */
class BinaryTemplateEndianTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return (List<Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "endian.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    @Test
    void switchesEndiannessRepeatedlyWithinOneTemplate() {
        BinaryTemplate template = template(
            "BigEndian();",
            "uint bigA;",
            "ushort bigB;",
            "LittleEndian();",
            "uint littleC;",
            "BigEndian();",
            "uint bigD;",
            "LittleEndian();",
            "ushort littleE;");

        byte[] payload = bytes(
            0x11, 0x22, 0x33, 0x44,         // bigA
            0x55, 0x66,                     // bigB
            0xAA, 0x99, 0x88, 0x77,         // littleC
            0xBB, 0xCC, 0xDD, 0xEE,         // bigD
            0x00, 0xFF);                    // littleE

        Assertions.assertFalse(template.isLittleEndianByDefault());
        Map<String, Object> root = template.decode(payload);
        Assertions.assertEquals(0x11223344L, root.get("bigA"));
        Assertions.assertEquals(0x5566L, root.get("bigB"));
        Assertions.assertEquals(0x778899AAL, root.get("littleC"));
        Assertions.assertEquals(0xBBCCDDEEL, root.get("bigD"));
        Assertions.assertEquals(0xFF00L, root.get("littleE"));
    }

    @Test
    void laterEndianCallDoesNotAffectEarlierFields() {
        // A trailing BigEndian() only applies to what follows it
        BinaryTemplate template = template(
            "ushort first;",
            "BigEndian();",
            "uint second;");

        Assertions.assertTrue(template.isLittleEndianByDefault());
        Map<String, Object> root = template.decode(bytes(0x34, 0x12, 0x11, 0x22, 0x33, 0x44));
        Assertions.assertEquals(0x1234L, root.get("first"));
        Assertions.assertEquals(0x11223344L, root.get("second"));
    }

    @Test
    void endianKeywordInsideCommentsOrStringsDoesNotChangeTheDefault() {
        BinaryTemplate commented = template(
            "// do not call BigEndian() here",
            "/* BigEndian() */",
            "uint value;");
        Assertions.assertTrue(commented.isLittleEndianByDefault());
        Assertions.assertEquals(0x04030201L, commented.decode(bytes(0x01, 0x02, 0x03, 0x04)).get("value"));

        BinaryTemplate inString = template(
            "char note[16];",
            "uint value;");
        inString.decode(bytes(0x00));
        Assertions.assertTrue(inString.isLittleEndianByDefault());
    }

    @Test
    void endianSwitchInsideStructPersistsAfterTheStruct() {
        // 010 Editor keeps a single endian state while interpreting, structs do not scope it
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    BigEndian();",
            "    uint inner;",
            "} Switch;",
            "Switch sw;",
            "uint after;");

        Map<String, Object> root = template.decode(bytes(
            0x11, 0x22, 0x33, 0x44,   // inner, big endian
            0x55, 0x66, 0x77, 0x88)); // after, still big endian

        Assertions.assertEquals(0x11223344L, map(root.get("sw")).get("inner"));
        Assertions.assertEquals(0x55667788L, root.get("after"));
    }

    @Test
    void callerDefaultIsUsedWhenTemplateDoesNotStateEndianness() {
        BinaryTemplate template = BinaryTemplate.parse("uint value;", "plain.bt", null);
        Assertions.assertTrue(template.isLittleEndianByDefault());
        Assertions.assertEquals(0x04030201L, template.decode(bytes(0x01, 0x02, 0x03, 0x04)).get("value"));
        // An explicit flag from the caller must win when the template stays silent
        Assertions.assertEquals(0x01020304L, template.decode(bytes(0x01, 0x02, 0x03, 0x04), false).get("value"));
    }

    @Test
    void endiannessAppliesToArraysFloatsAndBitfieldPacking() {
        BinaryTemplate template = template(
            "BigEndian();",
            "ushort values[2];",
            "float ratio;",
            "typedef struct {",
            "    uchar hi : 4;",
            "    uchar lo : 4;",
            "} Nibbles;",
            "Nibbles nibbles;",
            "LittleEndian();",
            "ushort tail;");

        byte[] payload = bytes(
            0x00, 0x01,               // values[0] = 1
            0x00, 0x02,               // values[1] = 2
            0x3F, 0xC0, 0x00, 0x00,   // ratio = 1.5f
            0xAB,                     // nibbles: high nibble first in big endian
            0x34, 0x12);              // tail, little endian

        Map<String, Object> root = template.decode(payload);
        Assertions.assertEquals(1L, list(root.get("values")).get(0));
        Assertions.assertEquals(2L, list(root.get("values")).get(1));
        Assertions.assertEquals(1.5d, (Double) root.get("ratio"), 1e-6);
        // Big endian packs bitfields left to right, so the first member takes the high nibble
        Map<String, Object> nibbles = map(root.get("nibbles"));
        Assertions.assertEquals(0xAL, nibbles.get("hi"));
        Assertions.assertEquals(0xBL, nibbles.get("lo"));
        Assertions.assertEquals(0x1234L, root.get("tail"));
    }

    @Test
    void supportsBitfieldDirectionHelpers() {
        // Explicit direction overrides the endianness derived default
        BinaryTemplate template = template(
            "LittleEndian();",
            "BitfieldLeftToRight();",
            "typedef struct {",
            "    uchar hi : 4;",
            "    uchar lo : 4;",
            "} Nibbles;",
            "Nibbles nibbles;");

        Map<String, Object> nibbles = map(template.decode(bytes(0xAB)).get("nibbles"));
        Assertions.assertEquals(0xAL, nibbles.get("hi"));
        Assertions.assertEquals(0xBL, nibbles.get("lo"));
    }

    @Test
    void defaultsToRightToLeftPackingInLittleEndian() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    uchar low : 4;",
            "    uchar high : 4;",
            "} Nibbles;",
            "Nibbles nibbles;");

        Map<String, Object> nibbles = map(template.decode(bytes(0xAB)).get("nibbles"));
        Assertions.assertEquals(0xBL, nibbles.get("low"));
        Assertions.assertEquals(0xAL, nibbles.get("high"));
    }
}
