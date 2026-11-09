package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Map;

/**
 * Template functions and the {@code read} attribute that makes them a formatter.
 * <p>A field such as {@code uint16 tempValue <read=DivideBy100>} is decoded as a number but shown as
 * the string the function returns, which is how 010 Editor presents scaled values like a
 * temperature in hundredths of a degree.</p>
 *
 * @author ptma
 */
class BinaryTemplateReadTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "read.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    @Test
    void readFunctionFormatsTheValue() {
        BinaryTemplate template = template(
            "string DivideBy100( uint16 raw ) {",
            "    string s;",
            "    SPrintf( s, \"%lg\", raw / 100.0 );",
            "    return s;",
            "}",
            "LittleEndian();",
            "uint16 tempValue<read=DivideBy100>;");

        Assertions.assertEquals("23.45", template.decode(bytes(0x29, 0x09)).get("tempValue"));
        // The decoded value stays a number for expressions, only the displayed text changes
        Assertions.assertEquals("0", template.decode(bytes(0x00, 0x00)).get("tempValue"));
    }

    @Test
    void readFunctionWorksInsideAStruct() {
        BinaryTemplate template = template(
            "typedef struct {",
            "    uint16 raw <read=DivideBy100>;",
            "    uchar tail;",
            "} Item;",
            "string DivideBy100( uint16 raw ) {",
            "    string s;",
            "    SPrintf( s, \"%lg\", raw / 100.0 );",
            "    return s;",
            "}",
            "LittleEndian();",
            "Item item;");

        Map<String, Object> item = map(template.decode(bytes(0x29, 0x09, 0x07)).get("item"));
        Assertions.assertEquals("23.45", item.get("raw"));
        Assertions.assertEquals(7L, item.get("tail"));
    }

    @Test
    void readWinsOverFormatAndEnumName() {
        BinaryTemplate template = template(
            "typedef enum <byte> { OK = 1 } Kind;",
            "string Describe( Kind kind ) {",
            "    string s;",
            "    SPrintf( s, \"kind:%d\", kind );",
            "    return s;",
            "}",
            "LittleEndian();",
            "Kind kind <read=Describe, format=hex>;");

        Assertions.assertEquals("kind:1", template.decode(bytes(0x01)).get("kind"));
    }

    @Test
    void undefinedReadFunctionKeepsTheDefaultDisplay() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar tag <read=NotInThisTemplate>;");

        Assertions.assertEquals(9L, template.decode(bytes(0x09)).get("tag"));
    }

    @Test
    void typedefCarriesTheReadFunction() {
        BinaryTemplate template = template(
            "string DivideBy100( uint16 raw ) {",
            "    string s;",
            "    SPrintf( s, \"%lg\", raw / 100.0 );",
            "    return s;",
            "}",
            "typedef uint16 Centi <read=DivideBy100>;",
            "LittleEndian();",
            "Centi scaled;",
            "uint16 plain;");

        Map<String, Object> root = template.decode(bytes(0x29, 0x09, 0x29, 0x09));
        Assertions.assertEquals("23.45", root.get("scaled"));
        // A plain uint16 of the same bytes keeps its numeric value
        Assertions.assertEquals(0x0929L, root.get("plain"));
    }

    @Test
    void readFunctionCanReceiveAStruct() {
        BinaryTemplate template = template(
            "typedef struct { uint16 value; } Scaled <read=ShowScaled>;",
            "string ShowScaled( Scaled &scaled ) {",
            "    string s;",
            "    SPrintf( s, \"%lg\", scaled.value / 100.0 );",
            "    return s;",
            "}",
            "LittleEndian();",
            "Scaled scaled;");

        Assertions.assertEquals("23.45", template.decode(bytes(0x29, 0x09)).get("scaled"));
    }

    @Test
    void readFunctionMayReturnANumber() {
        BinaryTemplate template = template(
            "int PlusOne( uchar value ) { return value + 1; }",
            "LittleEndian();",
            "uchar tag <read=PlusOne>;");

        Assertions.assertEquals(42L, template.decode(bytes(41)).get("tag"));
    }

    @Test
    void sprintfHandlesTheConversionsTemplatesUse() {
        Assertions.assertEquals("-58", formatted("%d"));
        Assertions.assertEquals("4294967238", formatted("%u"));
        Assertions.assertEquals("FFFFFFC6", formatted("%08X"));
        Assertions.assertEquals("ffffffc6", formatted("%x"));
        Assertions.assertEquals("  -58", formatted("%5d"));
        Assertions.assertEquals("-58  |", formatted("%-5d|"));
        Assertions.assertEquals("-58.00", formatted("%.2f"));
        Assertions.assertEquals("-58", formatted("%lg"));
        Assertions.assertEquals("-58", formatted("%ld"));
        Assertions.assertEquals("18446744073709551558", formatted("%llu"));
        Assertions.assertEquals("100%", formatted("100%%"));
        Assertions.assertEquals("v=-58", formatted("v=%d"));
    }

    /** {@code %lg} of a value that is already integral drops the decimal part, like C. */
    private static String formatted(String format) {
        BinaryTemplate template = template(
            "string Fmt( int raw ) {",
            "    string s;",
            "    SPrintf( s, \"" + format + "\", raw, raw );",
            "    return s;",
            "}",
            "LittleEndian();",
            "int value <read=Fmt>;");
        return String.valueOf(template.decode(bytes(0xC6, 0xFF, 0xFF, 0xFF)).get("value"));
    }

    @Test
    void generalConversionDropsTrailingZeros() {
        BinaryTemplate template = template(
            "string Fmt( double value ) {",
            "    string s;",
            "    SPrintf( s, \"%lg\", value );",
            "    return s;",
            "}",
            "LittleEndian();",
            "float ratio <read=Fmt>;");

        // 1.5f
        Assertions.assertEquals("1.5", template.decode(bytes(0x00, 0x00, 0xC0, 0x3F)).get("ratio"));
        // 100.0f
        Assertions.assertEquals("100", template.decode(bytes(0x00, 0x00, 0xC8, 0x42)).get("ratio"));
    }

    @Test
    void functionVariablesStayOutOfTheResult() {
        BinaryTemplate template = template(
            "string DivideBy100( uint16 raw ) {",
            "    string s;",
            "    SPrintf( s, \"%lg\", raw / 100.0 );",
            "    return s;",
            "}",
            "LittleEndian();",
            "uint16 tempValue<read=DivideBy100>;");

        Map<String, Object> root = template.decode(bytes(0x29, 0x09));
        Assertions.assertEquals(1, root.size());
        Assertions.assertTrue(root.containsKey("tempValue"));
    }

    @Test
    void functionsCanCallOtherFunctions() {
        BinaryTemplate template = template(
            "int Add( int a, int b ) { return a + b; }",
            "int Scale( int a ) { return Add( a, a ) * 2; }",
            "LittleEndian();",
            "uchar tag;",
            "local int scaled = Scale( tag );");

        Assertions.assertEquals(12L, template.decode(bytes(3)).get("scaled"));
    }

    @Test
    void arrayParameterIsPassedAsAWhole() {
        BinaryTemplate template = template(
            "string Join( uchar data[] ) {",
            "    string s;",
            "    SPrintf( s, \"%02X%02X\", data[0], data[1] );",
            "    return s;",
            "}",
            "LittleEndian();",
            "uchar mac[2] <read=Join>;");

        Assertions.assertEquals("ABCD", template.decode(bytes(0xAB, 0xCD)).get("mac"));
    }

    @Test
    void loopInsideAFunctionDoesNotStopTheDecode() {
        BinaryTemplate template = template(
            "int Count( uchar limit ) {",
            "    local int i;",
            "    local int seen;",
            "    for (i = 0; i < limit; i++) {",
            "        if (i == 2) { break; }",
            "        seen = seen + 1;",
            "    }",
            "    return seen;",
            "}",
            "LittleEndian();",
            "uchar limit;",
            "local int counted = Count( limit );",
            "uchar next;");

        Map<String, Object> root = template.decode(bytes(9, 4));
        Assertions.assertEquals(2L, root.get("counted"));
        Assertions.assertEquals(4L, root.get("next"));
    }

    @Test
    void runawayRecursionFailsInsteadOfOverflowingTheStack() {
        BinaryTemplate template = template(
            "int Loop( uchar value ) { return Loop( value ); }",
            "LittleEndian();",
            "uchar tag <read=Loop>;");

        Assertions.assertThrows(BtParseException.class, () -> template.decode(bytes(1)));
    }
}
