package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * {@code char} handling: a template character is a single byte mapped to the matching ASCII
 * character, while {@code char[]} is the 010 Editor string type terminated by a null byte.
 *
 * @author ptma
 */
class BinaryTemplateCharTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "char.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    @Test
    void singleCharIsRenderedAsAsciiCharacter() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "char letter;",
            "char digit;",
            "char space;");

        Map<String, Object> root = template.decode(bytes('A', '7', ' '));
        Assertions.assertEquals("A", root.get("letter"));
        Assertions.assertEquals("7", root.get("digit"));
        Assertions.assertEquals(" ", root.get("space"));
    }

    @Test
    void controlAndHighBytesStillMapToTheirCharacter() {
        // A template char always holds one byte, so nothing is dropped or turned into a number
        BinaryTemplate template = template(
            "LittleEndian();",
            "char nul;",
            "char tab;",
            "char high;",
            "char latin1;");

        Map<String, Object> root = template.decode(bytes(0x00, 0x09, 0xFF, 0xB5));
        Assertions.assertEquals("\u0000", root.get("nul"));
        Assertions.assertEquals("\t", root.get("tab"));
        // 0xFF arrives as -1 from the signed read and must be masked back to 0xFF
        Assertions.assertEquals("\u00FF", root.get("high"));
        Assertions.assertEquals("\u00B5", root.get("latin1"));
    }

    @Test
    void byteAndInt8RemainNumeric() {
        // byte/int8 share the size of char in 010 Editor but are numbers, not characters
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte b;",
            "int8 i;",
            "uchar u;",
            "char c;");

        Map<String, Object> root = template.decode(bytes(0x41, 0x42, 0x43, 0x44));
        Assertions.assertEquals(65L, root.get("b"));
        Assertions.assertEquals(66L, root.get("i"));
        Assertions.assertEquals(67L, root.get("u"));
        Assertions.assertEquals("D", root.get("c"));
    }

    @Test
    void charArrayIsReadAsNullTerminatedString() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "char mac[12];");

        Map<String, Object> root = template.decode(bytes('A', '1', 'B', '2', 0, 'X', 'Y', 0, 0, 0, 0, 0));
        // Stops at the first null byte and drops the padding
        Assertions.assertEquals("A1B2", root.get("mac"));
    }

    @Test
    void charArrayWithoutTerminatorUsesTheWholeField() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "char id[4];");

        Assertions.assertEquals("ABCD", template.decode(bytes('A', 'B', 'C', 'D')).get("id"));
    }

    @Test
    void charArrayDecodesBytesAboveOneHundredTwentySevenOneToOne() {
        // UTF-8 would need a continuation byte here and corrupt the value
        BinaryTemplate template = template(
            "LittleEndian();",
            "char name[8];");

        Map<String, Object> root = template.decode(bytes('A', 0xB5, 'C', 0, 0, 0, 0, 0));
        String value = (String) root.get("name");
        Assertions.assertEquals(3, value.length());
        Assertions.assertEquals('A', value.charAt(0));
        Assertions.assertEquals('\u00B5', value.charAt(1));
        Assertions.assertEquals('C', value.charAt(2));
    }

    @Test
    void charArrayOfStructsKeepsCharArrayTextPerMember() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    char code[4];",
            "    uchar level;",
            "} Item;",
            "uchar count;",
            "Item items[count];");

        byte[] payload = bytes(2,
            'A', 'A', 0, 0, 1,
            'B', 'B', 0, 0, 2);

        List<Object> items = (List<Object>) template.decode(payload).get("items");
        Assertions.assertEquals(2, items.size());
        Assertions.assertEquals("AA", map(items.get(0)).get("code"));
        Assertions.assertEquals(1L, map(items.get(0)).get("level"));
        Assertions.assertEquals("BB", map(items.get(1)).get("code"));
    }

    @Test
    void utf8TextStillDecodesThroughCharArrays() {
        // Multi-byte UTF-8 is a sequence of char bytes, so it survives character by character
        byte[] text = "中".getBytes(StandardCharsets.UTF_8);
        BinaryTemplate template = template(
            "LittleEndian();",
            "char name[8];");

        Map<String, Object> root = template.decode(new byte[]{
            text[0], text[1], text[2], 0, 0, 0, 0, 0});
        // Each byte maps to its own character; the raw bytes are preserved
        String value = (String) root.get("name");
        Assertions.assertEquals(3, value.length());
        Assertions.assertEquals((char) (text[0] & 0xFF), value.charAt(0));
        Assertions.assertEquals((char) (text[1] & 0xFF), value.charAt(1));
        Assertions.assertEquals((char) (text[2] & 0xFF), value.charAt(2));
    }

    @Test
    void charScalarFieldInStructIsAscii() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    char tag;",
            "    ushort version;",
            "} Head;",
            "Head head;");

        Map<String, Object> head = map(template.decode(bytes('T', 0x02, 0x01)).get("head"));
        Assertions.assertEquals("T", head.get("tag"));
        Assertions.assertEquals(0x0102L, head.get("version"));
    }

    @Test
    void charArrayInsideUnionIsText() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef union {",
            "    uint asInt;",
            "    char asText[4];",
            "} Value;",
            "Value value;",
            "uchar after;");

        // 'A','B',0,0 -> text "AB"; asInt reads the same bytes little endian
        Map<String, Object> value = map(template.decode(bytes('A', 'B', 0, 0, 0x7F)).get("value"));
        Assertions.assertEquals("AB", value.get("asText"));
        Assertions.assertEquals(0x00004241L, value.get("asInt"));
    }

    @Test
    void formatHexOnCharKeepsTheAsciiRendering() {
        // A char is a character first, the numeric format applies to its code point
        BinaryTemplate template = template(
            "LittleEndian();",
            "char letter <format=hex>;",
            "uchar code <format=hex>;");

        Map<String, Object> root = template.decode(bytes('A', 0x41));
        Assertions.assertEquals("A", root.get("letter"));
        Assertions.assertEquals("0x41", root.get("code"));
    }

    @Test
    void wideCharScalarKeepsItsSixteenBits() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "wchar_t wide;",
            "wchar_t nonLatin;");

        // 0x4E2D is the CJK character 中, well above a single byte
        Map<String, Object> root = template.decode(new byte[]{
            0x41, 0x00,
            0x2D, 0x4E});
        Assertions.assertEquals("A", root.get("wide"));
        Assertions.assertEquals("\u4E2D", root.get("nonLatin"));
    }

    @Test
    void wstringStillReadsAsWideText() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "wstring text;");

        Map<String, Object> root = template.decode(new byte[]{
            'h', 0x00, 'i', 0x00, 0x00, 0x00});
        Assertions.assertEquals("hi", root.get("text"));
    }
}
