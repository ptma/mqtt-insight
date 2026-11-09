package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Map;

/**
 * Comparisons follow the signedness and width of the field they test.
 * <p>A signed {@code byte tag} holding {@code 0xC6} is read as {@code -58}. Comparing it against the
 * plain literal {@code 198} never matches, so both sides of a comparison (and of a {@code case}
 * label) are read through the declared type of the operand instead.</p>
 *
 * @author ptma
 */
class BinaryTemplateSignedComparisonTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "compare.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    @Test
    void signedByteMatchesHexadecimalLiteral() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte tag;",
            "if (tag == 0xC6) {",
            "    uchar matched;",
            "}");

        Assertions.assertEquals(7L, template.decode(bytes(0xC6, 7)).get("matched"));
        Assertions.assertFalse(template.decode(bytes(0x01, 7)).containsKey("matched"));
    }

    @Test
    void literalOnTheLeftIsCoercedToo() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte tag;",
            "if (0xC6 == tag) {",
            "    uchar matched;",
            "}");

        Assertions.assertEquals(7L, template.decode(bytes(0xC6, 7)).get("matched"));
    }

    @Test
    void inequalityDoesNotMatchTheSameValue() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte tag;",
            "if (tag != 0xC6) {",
            "    uchar other;",
            "}");

        Assertions.assertFalse(template.decode(bytes(0xC6, 7)).containsKey("other"));
        Assertions.assertEquals(7L, template.decode(bytes(0xC5, 7)).get("other"));
    }

    @Test
    void switchCasesMatchSignedFields() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte tag;",
            "switch (tag) {",
            "    case 0xC6: uchar matched; break;",
            "    default: uchar other; break;",
            "}");

        Map<String, Object> root = template.decode(bytes(0xC6, 9));
        Assertions.assertEquals(9L, root.get("matched"));
        Assertions.assertFalse(root.containsKey("other"));

        Map<String, Object> other = template.decode(bytes(0x01, 9));
        Assertions.assertEquals(9L, other.get("other"));
        Assertions.assertFalse(other.containsKey("matched"));
    }

    @Test
    void unsignedFieldsKeepTheirOwnRange() {
        BinaryTemplate single = template(
            "LittleEndian();",
            "uchar tag;",
            "if (tag == 0xC6) {",
            "    uchar tagHit;",
            "}");
        Assertions.assertEquals(3L, single.decode(bytes(0xC6, 3)).get("tagHit"));
        Assertions.assertFalse(single.decode(bytes(0x46, 3)).containsKey("tagHit"));

        BinaryTemplate wide = template(
            "LittleEndian();",
            "ushort value;",
            "if (value == 0xFFFF) {",
            "    uchar wideHit;",
            "}");
        Assertions.assertEquals(4L, wide.decode(bytes(0xFF, 0xFF, 4)).get("wideHit"));
    }

    @Test
    void fullWidthSignedValueMatchesHexadecimalLiteral() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "int value;",
            "if (value == 0xFFFFFFFF) {",
            "    uchar matched;",
            "}");

        Assertions.assertEquals(4L, template.decode(bytes(0xFF, 0xFF, 0xFF, 0xFF, 4)).get("matched"));
        Assertions.assertFalse(template.decode(bytes(0x01, 0, 0, 0, 4)).containsKey("matched"));
    }

    @Test
    void relationalOperatorsUseTheFieldSignedness() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte tag;",
            "if (tag < 0) {",
            "    uchar negative;",
            "}");

        Assertions.assertEquals(1L, template.decode(bytes(0xC6, 1)).get("negative"));
        Assertions.assertFalse(template.decode(bytes(0x06, 1)).containsKey("negative"));
    }

    @Test
    void structMembersAndArrayElementsAreCoerced() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef struct {",
            "    byte type;",
            "    byte tags[2];",
            "} Head;",
            "Head head;",
            "if (head.type == 0xC6) {",
            "    uchar memberHit;",
            "}",
            "if (head.tags[1] == 0xC6) {",
            "    uchar elementHit;",
            "}");

        // type == 0xC6, tags = {0x00, 0xC6}, then only one branch runs and reads one byte
        Assertions.assertEquals(8L, template.decode(bytes(0xC6, 0x00, 0x00, 8)).get("memberHit"));
        Assertions.assertEquals(9L, template.decode(bytes(0x00, 0x00, 0xC6, 9)).get("elementHit"));
    }

    @Test
    void enumFieldsFollowTheirBaseType() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "typedef enum <byte> {",
            "    OK = 0x00,",
            "    AUTH = 0xC6",
            "} Kind;",
            "Kind kind;",
            "switch (kind) {",
            "    case 0xC6: uchar matched; break;",
            "    default: uchar other; break;",
            "}");

        Map<String, Object> root = template.decode(bytes(0xC6, 2));
        Assertions.assertEquals(2L, root.get("matched"));
        Assertions.assertFalse(root.containsKey("other"));
    }

    @Test
    void castTruncatesToTheTargetType() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "int value;",
            "if ((byte)value == 0xC6) {",
            "    uchar matched;",
            "}");

        Assertions.assertEquals(1L, template.decode(bytes(0xC6, 0, 0, 0, 1)).get("matched"));
    }

    @Test
    void floatingPointAndStringComparisonsAreUntouched() {
        BinaryTemplate floatTemplate = template(
            "LittleEndian();",
            "float ratio;",
            "if (ratio == 1.5) {",
            "    uchar floatHit;",
            "}");
        Assertions.assertEquals(4L, floatTemplate.decode(bytes(0x00, 0x00, 0xC0, 0x3F, 4)).get("floatHit"));

        BinaryTemplate stringTemplate = template(
            "LittleEndian();",
            "char name[3];",
            "if (name == \"AB\") {",
            "    uchar stringHit;",
            "}");
        Assertions.assertEquals(5L, stringTemplate.decode(bytes('A', 'B', 0, 5)).get("stringHit"));
    }

    @Test
    void comparesTwoFieldsOfTheSameType() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte left;",
            "byte right;",
            "if (left == right) {",
            "    uchar same;",
            "}");

        Assertions.assertEquals(1L, template.decode(bytes(0xC6, 0xC6, 1)).get("same"));
        Assertions.assertFalse(template.decode(bytes(0xC6, 0x06, 1)).containsKey("same"));
    }

    @Test
    void sameWidthMixedSignednessComparesEqualBitPatterns() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar unsignedTag;",
            "byte signedTag;",
            "if (unsignedTag == signedTag) {",
            "    uchar same;",
            "}");

        Assertions.assertEquals(1L, template.decode(bytes(0xC6, 0xC6, 1)).get("same"));
        Assertions.assertFalse(template.decode(bytes(0xC6, 0x1E, 1)).containsKey("same"));
    }

    @Test
    void signedOperandMakesTheComparisonSignedRegardlessOfOperandOrder() {
        // 6 against -58: signed says 6 is larger, unsigned would read 0xC6 as 198 and say smaller.
        // The signed field sits on the right so an unsigned type cannot win just by coming first.
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar unsignedTag;",
            "byte signedTag;",
            "if (unsignedTag > signedTag) {",
            "    uchar larger;",
            "}");

        Assertions.assertEquals(1L, template.decode(bytes(0x06, 0xC6, 1)).get("larger"));
        Assertions.assertFalse(template.decode(bytes(0xC6, 0x06, 1)).containsKey("larger"));
    }

    @Test
    void signednessSurvivesWideningToTheOtherOperand() {
        // -58 is smaller than 30 once the sign is kept; interpreted unsigned after widening it
        // would be 65478 and look larger.
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte narrow;",
            "ushort wide;",
            "if (narrow < wide) {",
            "    uchar lower;",
            "}");

        Assertions.assertEquals(1L, template.decode(bytes(0xC6, 0x1E, 0x00, 1)).get("lower"));
        Assertions.assertFalse(template.decode(bytes(0xC6, 0xC6, 0xFF, 1)).containsKey("lower"));
    }

    @Test
    void mixedWidthComparisonsKeepTheSignBit() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "byte narrow;",
            "ushort wide;",
            "if (narrow == wide) {",
            "    uchar same;",
            "}");

        // -1 widened to a signed short is 0xFFFF, the value the other field holds
        Assertions.assertEquals(1L, template.decode(bytes(0xFF, 0xFF, 0xFF, 1)).get("same"));
        // -58 widened is 0xFFC6, which is not the 0x00C6 the other field holds
        Assertions.assertFalse(template.decode(bytes(0xC6, 0xC6, 0x00, 1)).containsKey("same"));
    }

    @Test
    void unsignedOperandsStayUnsigned() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uint big;",
            "if (big > 0x7FFFFFFF) {",
            "    uchar high;",
            "}");

        Assertions.assertEquals(1L, template.decode(bytes(0xFF, 0xFF, 0xFF, 0xFF, 1)).get("high"));
        Assertions.assertFalse(template.decode(bytes(0x00, 0x00, 0x00, 0x00, 1)).containsKey("high"));
    }
}
