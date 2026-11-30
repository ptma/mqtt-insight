package com.mqttinsight.codec.bt;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

/**
 * Environment variables injected into a decode and read by {@code GetEnv}.
 *
 * @author ptma
 */
class BinaryTemplateEnvTest {

    private static BinaryTemplate template(String... lines) {
        return BinaryTemplate.parse(String.join("\n", lines), "env.bt", null);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }

    @Test
    void getEnvReadsAnInjectedVariable() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar tag;",
            "if (GetEnv(\"MODE\") == \"extended\") {",
            "    uchar extra;",
            "}");

        Map<String, Object> root = template.decode(bytes(7, 9), Map.of("MODE", "extended"));
        Assertions.assertEquals(7L, root.get("tag"));
        Assertions.assertEquals(9L, root.get("extra"));

        // Without the variable the branch is not taken
        Map<String, Object> plain = template.decode(bytes(7, 9));
        Assertions.assertFalse(plain.containsKey("extra"));
    }

    @Test
    void unknownVariableIsAnEmptyString() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "if (GetEnv(\"MISSING\") == \"\") {",
            "    uchar fallback;",
            "}");

        Assertions.assertEquals(5L, template.decode(bytes(5)).get("fallback"));
    }

    @Test
    void valueIsUsableAsANumber() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "local int len = GetEnv(\"LEN\");",
            "uchar data[len];",
            "uchar tail;");

        Map<String, Object> root = template.decode(bytes(1, 2, 3, 4), Map.of("LEN", "3"));
        Assertions.assertEquals(3, ((java.util.List<?>) root.get("data")).size());
        Assertions.assertEquals(4L, root.get("tail"));
    }

    @Test
    void setEnvIsVisibleToLaterReads() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "SetEnv(\"TAG\", \"7\");",
            "local int value = GetEnv(\"TAG\");",
            "uchar payload[value];");

        Map<String, Object> root = template.decode(bytes(1, 2, 3, 4, 5, 6, 7, 8), Map.of("TAG", "1"));
        Assertions.assertEquals(7, ((java.util.List<?>) root.get("payload")).size());
    }

    @Test
    void theInjectedMapIsCopiedNotShared() {
        Map<String, String> env = new HashMap<>(Map.of("TAG", "1"));
        BinaryTemplate template = template(
            "LittleEndian();",
            "SetEnv(\"TAG\", \"changed\");",
            "local string seen;",
            "SPrintf(seen, \"%s\", GetEnv(\"TAG\"));");

        Map<String, Object> root = template.decode(bytes(), env);
        Assertions.assertEquals("changed", root.get("seen"));
        Assertions.assertEquals("1", env.get("TAG"));
    }

    @Test
    void immutableMapFromMapOfWorks() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "local int n = GetEnv(\"COUNT\");",
            "uchar items[n];");

        Assertions.assertEquals(2,
            ((java.util.List<?>) template.decode(bytes(1, 2), Map.of("COUNT", "2")).get("items")).size());
    }

    @Test
    void aCharArrayVariableCanNameTheVariable() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar key[3];",
            "if (GetEnv(key) == \"v2\") {",
            "    uchar version2;",
            "}");

        Map<String, Object> root = template.decode(bytes('K', 0, 0, 3), Map.of("K", "v2"));
        Assertions.assertEquals(3L, root.get("version2"));
    }

    @Test
    void aNullEnvironmentIsTreatedAsEmpty() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "if (GetEnv(\"ANY\") == \"\") {",
            "    uchar ok;",
            "}");

        Assertions.assertEquals(1L,
            template.decode(bytes(1), (Map<String, String>) null).get("ok"));
    }

    @Test
    void environmentValuesStayOutOfTheResultTree() {
        BinaryTemplate template = template(
            "LittleEndian();",
            "uchar tag;");

        Map<String, Object> root = template.decode(bytes(1), Map.of("HIDDEN", "x"));
        Assertions.assertEquals(java.util.Set.of("tag"), root.keySet());
    }

    @Test
    void getEnvWorksWithAnExplicitEndianness() {
        BinaryTemplate template = template(
            "ushort value;");

        Map<String, Object> root = template.decode(bytes(0x01, 0x02), false, Map.of("K", "v"));
        Assertions.assertEquals(0x0102L, root.get("value"));
    }

    @Test
    void getEnvIsUsableInsideAReadFunction() {
        BinaryTemplate template = template(
            "string Show( uint16 raw ) {",
            "    string s;",
            "    if (GetEnv(\"UNIT\") == \"mV\") { SPrintf(s, \"%dmV\", raw); }",
            "    else { SPrintf(s, \"%d\", raw); }",
            "    return s;",
            "}",
            "LittleEndian();",
            "uint16 voltage <read=Show>;");

        Assertions.assertEquals("3300mV",
            template.decode(bytes(0xE4, 0x0C), Map.of("UNIT", "mV")).get("voltage"));
        Assertions.assertEquals("3300",
            template.decode(bytes(0xE4, 0x0C)).get("voltage"));
    }
}
