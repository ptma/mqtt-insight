package com.mqttinsight.codec.bt;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.io.IORuntimeException;
import lombok.Getter;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A compiled 010 Editor binary template.
 * <p>Parses a {@code .bt} file once and can then decode any number of payloads into a nested
 * {@code Map}, following the structure defined by the template.</p>
 * <pre>{@code
 * BinaryTemplate template = BinaryTemplate.load(new File("some.bt"));
 * Map<String, Object> decoded = template.decode(payload);
 * // Environment variables, readable from the template through GetEnv("NAME")
 * Map<String, Object> withEnv = template.decode(payload, Map.of("PROTOCOL", "v2"));
 * }</pre>
 *
 * @author ptma
 */
public final class BinaryTemplate {

    @Getter
    private final String name;
    private final BtStmt.Block body;
    private final Map<String, BtStructDef> structs;
    private final Map<String, BtEnumDef> enums;
    private final Map<String, Long> constants;
    private final Map<String, BtFunctionDef> functions;
    @Getter
    private final boolean littleEndianByDefault;

    private BinaryTemplate(String name, BtStmt.Block body, Map<String, BtStructDef> structs,
                           Map<String, BtEnumDef> enums, Map<String, Long> constants,
                           Map<String, BtFunctionDef> functions, boolean littleEndianByDefault) {
        this.name = name;
        this.body = body;
        this.structs = structs;
        this.enums = enums;
        this.constants = constants;
        this.functions = functions;
        this.littleEndianByDefault = littleEndianByDefault;
    }

    /**
     * Load and compile a template file.
     *
     * @throws BtParseException when the template syntax is not supported
     */
    public static BinaryTemplate load(File file) {
        if (file == null || !file.isFile()) {
            throw new BtParseException("Template file does not exist: " + file);
        }
        try {
            return parse(FileUtil.readUtf8String(file), file.getName(), file.getParentFile());
        } catch (IORuntimeException e) {
            throw new BtParseException("Failed to read template file " + file.getAbsolutePath(), e);
        }
    }

    public static BinaryTemplate load(String path) {
        return load(new File(path));
    }

    /**
     * Compile template source text.
     *
     * @param source   template source
     * @param fileName name used in error messages
     * @param baseDir  directory used to resolve {@code #include}, may be {@code null}
     */
    public static BinaryTemplate parse(String source, String fileName, File baseDir) {
        List<BtToken> tokens = BtPreprocessor.preprocess(source, fileName, baseDir);
        BtParser parser = new BtParser(tokens);
        BtStmt.Block body = parser.parse();
        // The default endianness is whatever the template states before the first variable is read.
        // Templates that never state one fall back to little endian, matching the 010 Editor default
        // for the payloads handled here; callers can still override it via decode(payload, flag).
        Boolean declared = parser.initialLittleEndian();
        boolean littleEndian = declared == null || declared;
        return new BinaryTemplate(fileName, body, parser.structs(), parser.enums(),
            parser.constants(), parser.functions(), littleEndian);
    }

    /**
     * Decode a payload into a nested map following the template structure.
     *
     * @param payload message payload
     * @return ordered map of template variables, nested structs become maps and arrays become lists
     */
    public Map<String, Object> decode(byte[] payload) {
        return decode(payload, littleEndianByDefault, null);
    }

    public Map<String, Object> decode(byte[] payload, boolean littleEndian) {
        return decode(payload, littleEndian, null);
    }

    /**
     * Decode with a set of environment variables, the counterpart of {@code -e NAME=VALUE} on the
     * 010 Editor command line. Templates read them through {@code GetEnv("NAME")}.
     *
     * @param payload     message payload
     * @param environment variable name to value, {@code null} for none
     */
    public Map<String, Object> decode(byte[] payload, Map<String, String> environment) {
        return decode(payload, littleEndianByDefault, environment);
    }

    /**
     * Decode with both an explicit endianness and a set of environment variables.
     *
     * @param payload     message payload
     * @param littleEndian first guess for fields read before the template states an endianness
     * @param environment variable name to value, {@code null} for none
     */
    public Map<String, Object> decode(byte[] payload, boolean littleEndian, Map<String, String> environment) {
        BtRuntime runtime = new BtRuntime(payload, littleEndian, structs, enums, functions);
        runtime.registerConstants(constants);
        runtime.setEnvironment(environment);
        try {
            body.exec(runtime);
        } catch (BtRuntime.ReturnSignal signal) {
            // `return` in the global scope ends the template
        }
        // Silently tolerate trailing bytes: CRC fields or padding may remain after the last struct
        return new LinkedHashMap<>(runtime.result());
    }

    @Getter
    public static final class Result {

        private final Map<String, Object> value;

        private final int consumed;

        private final int length;

        private final List<String> output;

        Result(Map<String, Object> value, int consumed, int length, List<String> output) {
            this.value = value;
            this.consumed = consumed;
            this.length = length;
            this.output = output;
        }

    }
}
