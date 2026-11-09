package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Tests for the 010 Editor binary template engine.
 *
 * @author ptma
 */
class BinaryTemplateTest {

    /** Minimal little endian writer used to build payloads for the tests. */
    static class Le {

        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Le u8(int value) {
            out.write(value & 0xFF);
            return this;
        }

        Le u16(int value) {
            out.write(value & 0xFF);
            out.write((value >>> 8) & 0xFF);
            return this;
        }

        Le u32(long value) {
            for (int i = 0; i < 4; i++) {
                out.write((int) ((value >>> (8 * i)) & 0xFF));
            }
            return this;
        }

        Le f32(float value) {
            return u32(Float.floatToIntBits(value) & 0xFFFFFFFFL);
        }

        Le ascii(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            out.write(bytes, 0, bytes.length);
            return this;
        }

        Le raw(int... values) {
            for (int value : values) {
                out.write(value & 0xFF);
            }
            return this;
        }

        byte[] toArray() {
            return out.toByteArray();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return (List<Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "inline.bt", null);
    }

    @Test
    void decodesStructsTypedefsAndDynamicArrays() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef ushort WORD;",
            "typedef struct {",
            "    WORD id;",
            "    char name[6];",
            "} Item;",
            "typedef struct {",
            "    uchar count;",
            "    Item items[count];",
            "    ushort tail;",
            "} Container;",
            "Container container;");

        byte[] payload = new Le()
            .u8(2)
            .u16(0x1234).ascii("AB").raw(0, 0, 0, 0)
            .u16(0x5678).ascii("C").raw(0, 0, 0, 0, 0)
            .u16(0x9ABC)
            .toArray();

        Map<String, Object> container = map(template.decode(payload, true).get("container"));
        Assertions.assertEquals(2L, container.get("count"));
        Assertions.assertEquals(0x1234L, map(list(container.get("items")).get(0)).get("id"));
        Assertions.assertEquals("AB", map(list(container.get("items")).get(0)).get("name"));
        Assertions.assertEquals("C", map(list(container.get("items")).get(1)).get("name"));
        Assertions.assertEquals(0x9ABCL, container.get("tail"));
    }

    @Test
    void decodesUnionSharingTheSameOffset() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef union {",
            "    uint asUint;",
            "    ushort asShorts[2];",
            "} Union;",
            "Union u;",
            "uchar after;");

        Map<String, Object> root = template.decode(new Le().raw(0x11, 0x22, 0x33, 0x44, 0xAA).toArray(), true);
        Map<String, Object> union = map(root.get("u"));
        Assertions.assertEquals(0x44332211L, union.get("asUint"));
        Assertions.assertEquals(0x2211L, list(union.get("asShorts")).get(0));
        // The union spans 4 bytes, the trailing byte is read right after it
        Assertions.assertEquals(0xAAL, root.get("after"));
    }

    @Test
    void decodesPackedBitfields() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    uchar flagA : 1;",
            "    uchar flagB : 1;",
            "    uchar rest : 6;",
            "} Flags;",
            "Flags flags;");

        // 0xA6 = 0b1010_0110: bit0 = 0, bit1 = 1, remaining six bits = 0b101001 = 41
        Map<String, Object> flags = map(template.decode(new Le().raw(0xA6).toArray(), true).get("flags"));
        Assertions.assertEquals(0L, flags.get("flagA"));
        Assertions.assertEquals(1L, flags.get("flagB"));
        Assertions.assertEquals(41L, flags.get("rest"));
    }

    @Test
    void collectsRepeatedDeclarationsIntoDuplicateArrays() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "local int i;",
            "for (i = 0; i < 3; i++)",
            "    ushort value;",
            "ushort sum;");

        Map<String, Object> root = template.decode(new Le().u16(1).u16(2).u16(3).u16(0).toArray(), true);
        Assertions.assertEquals(List.of(1L, 2L, 3L), root.get("value"));
        Assertions.assertEquals(0L, root.get("sum"));
    }

    @Test
    void supportsPreprocessorMacros() {
        BinaryTemplate template = template(
            "#define NAME_SIZE 4",
            "#ifndef NAMESIZE",
            "#define NAMESIZE NAME_SIZE",
            "#endif",
            "LittleEndian();",
            "typedef struct {",
            "    char name[NAMESIZE];",
            "} Head;",
            "Head head;");

        Map<String, Object> head = map(template.decode(new Le().ascii("TEST").toArray(), true).get("head"));
        Assertions.assertEquals("TEST", head.get("name"));
    }

    @Test
    void honoursEndianCallsInsideTheTemplate() {
        BinaryTemplate template = template(
            "BigEndian();",
            "uint value;");

        // The template switches to big endian, the caller default must be overridden
        Assertions.assertEquals(0x12345678L, template.decode(new Le().raw(0x12, 0x34, 0x56, 0x78).toArray(), true).get("value"));
    }

    @Test
    void rendersCharArraysAndEnumMembers() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef enum <uint> {",
            "    FIRST = 1,",
            "    SECOND = 2",
            "} Kind;",
            "typedef struct {",
            "    Kind kind;",
            "    char label[8];",
            "    string tail;",
            "} Body;",
            "Body body;");

        byte[] payload = new Le().u32(2).ascii("mqtt").raw(0, 0, 0, 0).ascii("ok").u8(0).toArray();
        Map<String, Object> body = map(template.decode(payload, true).get("body"));
        // Enum members are shown by name but remain usable as numbers in expressions
        Assertions.assertEquals("SECOND", body.get("kind"));
        Assertions.assertEquals("mqtt", body.get("label"));
        Assertions.assertEquals("ok", body.get("tail"));
    }

    @Test
    void reportsConsumedBytesForTruncatedPayloads() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uint first;",
            "uint second;");

        Map<String, Object> result = template.decode(new Le().u32(7).toArray(), true);
        Assertions.assertEquals(7L, result.get("first"));
        Assertions.assertEquals(0L, result.get("second"));

    }
}
