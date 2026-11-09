package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

/**
 * {@code FEof()} drives "read until the payload is exhausted" loops. The reader never moves the
 * cursor past the end, so a {@code while (!FEof())} body that consumes at least one byte always
 * terminates.
 *
 * @author ptma
 */
class BinaryTemplateLoopTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return (List<Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "loop.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    @Test
    void readsUntilEndOfFile() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "while (!FEof()) {",
            "    uchar value;",
            "}");

        Map<String, Object> root = template.decode(bytes(0x11, 0x22, 0x33, 0x44));
        List<Object> values = list(root.get("value"));
        Assertions.assertEquals(4, values.size());
        Assertions.assertEquals(0x11L, values.get(0));
        Assertions.assertEquals(0x44L, values.get(3));
    }

    @Test
    void reportsEndOfFileOnlyAfterTheLastByte() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "local int atStart;",
            "atStart = FEof();",
            "uchar only;",
            "local int afterLast;",
            "afterLast = FEof();");

        Map<String, Object> root = template.decode(bytes(0xAA));
        Assertions.assertEquals(0L, root.get("atStart"));
        Assertions.assertEquals(1L, root.get("afterLast"));

        // An empty payload is already at the end when decoding starts
        Map<String, Object> empty = template.decode(new byte[0]);
        Assertions.assertEquals(1L, empty.get("atStart"));
    }

    @Test
    void notAtEndWhenBytesRemain() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar first;",
            "local int more;",
            "more = FEof();",
            "uchar second;");

        Map<String, Object> root = template.decode(bytes(0x01, 0x02));
        Assertions.assertEquals(0L, root.get("more"));
        Assertions.assertEquals(0x02L, root.get("second"));
    }

    @Test
    void readsLengthPrefixedRecordsUntilEndOfFile() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "while (!FEof()) {",
            "    uchar length;",
            "    char body[length];",
            "}");

        Map<String, Object> root = template.decode(bytes(3, 'A', 'B', 'C', 2, 'D', 'E'));
        List<Object> lengths = list(root.get("length"));
        List<Object> bodies = list(root.get("body"));
        Assertions.assertEquals(2, lengths.size());
        Assertions.assertEquals(3L, lengths.get(0));
        Assertions.assertEquals("ABC", bodies.get(0));
        Assertions.assertEquals("DE", bodies.get(1));
    }

    @Test
    void readsStructsUntilEndOfFile() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    ushort id;",
            "    uchar flag;",
            "} Entry;",
            "while (!FEof()) {",
            "    Entry entry;",
            "}");

        Map<String, Object> root = template.decode(bytes(0x01, 0x00, 0xAA, 0x02, 0x00, 0xBB));
        List<Object> entries = list(root.get("entry"));
        Assertions.assertEquals(2, entries.size());
        Assertions.assertEquals(1L, map(entries.get(0)).get("id"));
        Assertions.assertEquals(0xAAL, map(entries.get(0)).get("flag"));
        Assertions.assertEquals(2L, map(entries.get(1)).get("id"));
    }

    @Test
    void supportsDoWhileAndMidLoopBreak() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "do {",
            "    uchar value;",
            "    if (value == 0) break;",
            "} while (!FEof());");

        // Reading stops at the terminator, the trailing byte is not consumed
        Map<String, Object> root = template.decode(bytes(0x01, 0x02, 0x00, 0x03));
        List<Object> values = list(root.get("value"));
        Assertions.assertEquals(3, values.size());
        Assertions.assertEquals(0L, values.get(2));
    }

    @Test
    void stopsWhenTheCursorIsMovedToTheEnd() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "while (!FEof()) {",
            "    uchar value;",
            "    if (value == 0xEE) FSeek(FileSize());",
            "}");

        Map<String, Object> root = template.decode(bytes(0x01, 0xEE, 0x03));
        Assertions.assertEquals(2, list(root.get("value")).size());
    }

    @Test
    void keepsTheFinalValueOfALocalCounter() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "local int count;",
            "count = 0;",
            "while (!FEof()) {",
            "    uchar value;",
            "    count = count + 1;",
            "}");

        Map<String, Object> root = template.decode(bytes(0x01, 0x02, 0x03));
        Assertions.assertEquals(3L, root.get("count"));
        Assertions.assertEquals(3, list(root.get("value")).size());
    }

    @Test
    void failsInsteadOfHangingWhenTheLoopNeverAdvances() {
        // The body reads nothing, so FEof() stays false forever
        BinaryTemplate template = template(
            "LittleEndian();",
            "while (!FEof()) {",
            "}");

        BtParseException error = Assertions.assertThrows(BtParseException.class,
            () -> template.decode(bytes(0x01, 0x02)));
        Assertions.assertTrue(error.getMessage().contains("FEof"), error.getMessage());
    }
}
