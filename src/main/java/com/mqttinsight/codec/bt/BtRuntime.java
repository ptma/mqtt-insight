package com.mqttinsight.codec.bt;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Execution context for a binary template.
 * <p>Template variables produce a nested structure of {@link LinkedHashMap} / {@link ArrayList}
 * values, mirroring the hierarchy shown in the 010 Editor results panel. Every scope keeps both the
 * raw values used by expressions and the display values written to the result, so enum members can
 * be reported by name while remaining comparable as numbers.</p>
 *
 * @author ptma
 */
@Slf4j
final class BtRuntime {

    /** Upper bound for a single array, protects against absurd sizes from damaged payloads. */
    private static final int MAX_ARRAY_ELEMENTS = 16 * 1024 * 1024;

    /** Upper bound for the loop iterations of one decode, protects against a runaway template. */
    private static final int MAX_LOOP_ITERATIONS = 1_000_000;

    /** Upper bound for nested template function calls, protects against runaway recursion. */
    private static final int MAX_CALL_DEPTH = 100;

    private final BtReader reader;
    private final BtStructValue global = new BtStructValue();
    private final List<Scope> scopes = new ArrayList<>();
    private final Map<String, Long> constants = new LinkedHashMap<>();
    private final Map<String, BtFunctionDef> functions;
    /** Values visible to {@code GetEnv} / {@code SetEnv}, injected by the caller. */
    private final Map<String, String> environment = new LinkedHashMap<>();

    /** Nesting depth of template function calls, see {@link #invokeFunction}. */
    private int callDepth;

    /** Render {@code char[]} members as text, which is how 010 Editor displays them. */
    private boolean textForCharArray = true;
    /** Replace enum values with their symbolic names in the result tree. */
    private boolean enumNames = true;
    /** Default display format set by {@code DisplayFormatHex()} and friends. */
    private BtFormat displayFormat = BtFormat.DEFAULT;
    /** Iterations executed by {@code while} / {@code for} loops, see {@link #loopGuard}. */
    private int loopIterations;

    BtRuntime(byte[] payload, boolean littleEndian, Map<String, BtStructDef> structs, Map<String, BtEnumDef> enums) {
        this(payload, littleEndian, structs, enums, null);
    }

    BtRuntime(byte[] payload, boolean littleEndian, Map<String, BtStructDef> structs, Map<String, BtEnumDef> enums,
              Map<String, BtFunctionDef> functions) {
        this.reader = new BtReader(payload, littleEndian);
        this.functions = functions == null ? Map.of() : functions;
        for (BtEnumDef enumDef : enums.values()) {
            constants.putAll(enumDef.constants);
        }
    }

    void setTextForCharArray(boolean textForCharArray) {
        this.textForCharArray = textForCharArray;
    }

    void setEnumNames(boolean enumNames) {
        this.enumNames = enumNames;
    }

    Map<String, Object> result() {
        return global;
    }

    int consumed() {
        return reader.position();
    }

    int totalLength() {
        return reader.length();
    }

    void log(String text) {
        log.info(text);
    }

    /**
     * Count one {@code while} / {@code for} iteration and abort when a template loops forever.
     * <p>A loop guarded by {@code !FEof()} terminates by itself once the payload is consumed, but a
     * body that reads nothing (or that reads past the end, where reads are padded with zeros without
     * moving the cursor) would spin forever and freeze the caller. Failing with a message is far
     * more useful than hanging the decoder.</p>
     */
    void loopGuard() {
        if (++loopIterations > MAX_LOOP_ITERATIONS) {
            throw new BtParseException("Loop ran more than " + MAX_LOOP_ITERATIONS
                + " times without finishing; the template probably never advances the file pointer"
                + " (guard the loop with FEof() or FTell() < FileSize())");
        }
    }

    void registerConstants(Map<String, Long> values) {
        constants.putAll(values);
    }

    /**
     * Install the environment variables readable by {@code GetEnv}.
     * <p>The values are copied, so a decode never writes back into the map owned by the caller and
     * an immutable map is accepted.</p>
     *
     * @param values variable name to value, {@code null} means no variables
     */
    void setEnvironment(Map<String, String> values) {
        environment.clear();
        if (values != null) {
            values.forEach((key, value) -> {
                if (key != null) {
                    environment.put(key, value == null ? "" : value);
                }
            });
        }
    }

    /**
     * Read an argument as text: {@code char[]} members arrive as a string, a numeric array is
     * decoded byte by byte, everything else falls back to {@code String.valueOf}.
     */
    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String string) {
            return string;
        }
        if (value instanceof List<?> list) {
            StringBuilder text = new StringBuilder(list.size());
            for (Object item : list) {
                long code = BtExpr.asLong(item) & 0xFF;
                if (code == 0) {
                    // C string semantics: the array ends at the first null byte
                    break;
                }
                text.append((char) code);
            }
            return text.toString();
        }
        return String.valueOf(value);
    }

    // ------------------------------------------------------------------
    // Scopes
    // ------------------------------------------------------------------

    /** A nested scope created by a struct or union instance. */
    private static final class Scope {

        private final BtStructDef definition;
        private final BtStructValue value;
        /** Offset of the first byte of this struct or union. */
        private final int start;
        /** Offset every union member is read from, {@code -1} for structs. */
        private final int unionBase;
        /** Largest union member size seen so far. */
        private int unionSize;

        Scope(BtStructDef definition, BtStructValue value, int start) {
            this.definition = definition;
            this.value = value;
            this.start = start;
            this.unionBase = definition != null && definition.isUnion() ? start : -1;
        }

        boolean isUnion() {
            return unionBase >= 0;
        }
    }

    private BtStructValue current() {
        return scopes.isEmpty() ? global : scopes.get(scopes.size() - 1).value;
    }

    /**
     * Start offset of the enclosing struct or union, used by {@code StartOf()} and by the
     * {@code localpos} attribute. Zero at the top level.
     */
    int currentStructBase() {
        return scopes.isEmpty() ? 0 : scopes.get(scopes.size() - 1).start;
    }

    Object resolve(String name) {
        for (int i = scopes.size() - 1; i >= 0; i--) {
            BtStructValue value = scopes.get(i).value;
            if (value.hasMember(name)) {
                return value.rawMember(name);
            }
        }
        if (global.hasMember(name)) {
            return global.rawMember(name);
        }
        return constants.get(name);
    }

    List<Object> resolveDuplicates(String name) {
        for (int i = scopes.size() - 1; i >= 0; i--) {
            BtStructValue value = scopes.get(i).value;
            if (value.hasMember(name)) {
                return value.rawDuplicates(name);
            }
        }
        return global.hasMember(name) ? global.rawDuplicates(name) : null;
    }

    /**
     * Declared type of a variable, used to compare it with the signedness and width it was read
     * with. Returns {@code null} for names the template did not declare (enum constants, struct
     * arguments) and for members whose type was not recorded.
     */
    BtType declaredType(String name) {
        for (int i = scopes.size() - 1; i >= 0; i--) {
            BtStructValue value = scopes.get(i).value;
            if (value.hasMember(name)) {
                return value.typeOf(name);
            }
        }
        return global.hasMember(name) ? global.typeOf(name) : null;
    }

    void assign(String name, Object value) {
        for (int i = scopes.size() - 1; i >= 0; i--) {
            BtStructValue scopeValue = scopes.get(i).value;
            if (scopeValue.hasMember(name)) {
                scopeValue.assign(name, value);
                return;
            }
        }
        if (global.hasMember(name)) {
            global.assign(name, value);
        } else {
            current().declare(name, value, value);
        }
    }

    Object call(String name, List<Object> args, int line) {
        return switch (name) {
            case "LittleEndian" -> {
                reader.setLittleEndian(true);
                yield null;
            }
            case "BigEndian" -> {
                reader.setLittleEndian(false);
                yield null;
            }
            case "BitfieldLeftToRight" -> {
                reader.setBitfieldRightToLeft(false);
                yield null;
            }
            case "BitfieldRightToLeft" -> {
                reader.setBitfieldRightToLeft(true);
                yield null;
            }
            case "BitfieldEnablePadding" -> {
                reader.setBitfieldPadding(true);
                yield null;
            }
            case "BitfieldDisablePadding" -> {
                reader.setBitfieldPadding(false);
                yield null;
            }
            case "BitfieldGetCurrentShift" -> (long) reader.bitfieldShift();
            case "BitfieldGetAutoCheckBox" -> 1L;
            case "BitfieldSetAutoCheckBox" -> null;
            case "FTell" -> (long) reader.position();
            case "FileSize" -> (long) reader.length();
            // FEof() drives "read until the payload is exhausted" loops: while (!FEof()) { ... }
            case "FEof" -> reader.remaining() <= 0 ? 1L : 0L;
            // Positioning functions allow parsing fields out of order
            case "FSeek" -> {
                if (args.isEmpty()) {
                    yield 0L;
                }
                long target = BtExpr.asLong(args.get(0));
                if (target < 0) {
                    throw BtParseException.at(line, "FSeek position cannot be negative: " + target);
                }
                reader.seek((int) Math.min(target, reader.length()));
                yield 0L;
            }
            case "FSkip" -> {
                if (args.isEmpty()) {
                    yield 0L;
                }
                long delta = BtExpr.asLong(args.get(0));
                // FSkip moves the cursor without clamping to zero on negative values
                reader.seek(reader.position() + (int) Math.max(delta, -reader.position()));
                yield 0L;
            }
            case "StartOf" -> (long) currentStructBase();
            case "ReadByte", "ReadUByte" -> (long) reader.peekByte(BtExpr.asLong(args.isEmpty() ? null : args.get(0)));
            case "ReadShort" -> reader.peekInteger(2, true, BtExpr.asLong(args.isEmpty() ? null : args.get(0)));
            case "ReadUShort" -> reader.peekInteger(2, false, BtExpr.asLong(args.isEmpty() ? null : args.get(0)));
            case "ReadInt" -> reader.peekInteger(4, true, BtExpr.asLong(args.isEmpty() ? null : args.get(0)));
            case "ReadUInt" -> reader.peekInteger(4, false, BtExpr.asLong(args.isEmpty() ? null : args.get(0)));
            case "ReadInt64" -> reader.peekInteger(8, true, BtExpr.asLong(args.isEmpty() ? null : args.get(0)));
            case "ReadUInt64" -> reader.peekInteger(8, false, BtExpr.asLong(args.isEmpty() ? null : args.get(0)));
            case "DisplayFormatHex", "DisplayFormatDecimal", "DisplayFormatOctal", "DisplayFormatBinary" -> {
                // Sets the default display format for following variables
                displayFormat = switch (name) {
                    case "DisplayFormatHex" -> BtFormat.HEX;
                    case "DisplayFormatOctal" -> BtFormat.OCTAL;
                    case "DisplayFormatBinary" -> BtFormat.BINARY;
                    default -> BtFormat.DECIMAL;
                };
                yield null;
            }
            case "DisplayFormatDecimalHex" -> {
                displayFormat = BtFormat.DECIMAL_HEX;
                yield null;
            }
            case "Strlen" -> args.isEmpty() || args.get(0) == null ? 0L : (long) String.valueOf(args.get(0)).length();
            case "Abs" -> {
                if (args.isEmpty()) {
                    yield 0L;
                }
                yield args.get(0) instanceof Double
                    ? (Object) Math.abs((Double) args.get(0))
                    : (Object) Math.abs(BtExpr.asLong(args.get(0)));
            }
            case "Min" ->
                args.size() < 2 ? 0L : (Object) Math.min(BtExpr.asLong(args.get(0)), BtExpr.asLong(args.get(1)));
            case "Max" ->
                args.size() < 2 ? 0L : (Object) Math.max(BtExpr.asLong(args.get(0)), BtExpr.asLong(args.get(1)));
            case "Ceil" -> args.isEmpty() ? 0L : (long) Math.ceil(BtExpr.asDouble(args.get(0)));
            case "Floor" -> args.isEmpty() ? 0L : (long) Math.floor(BtExpr.asDouble(args.get(0)));
            case "Sqrt" -> args.isEmpty() ? 0d : Math.sqrt(BtExpr.asDouble(args.get(0)));
            case "Printf", "Print" -> {
                log(args.isEmpty() ? "" : String.valueOf(args.get(0)));
                yield null;
            }
            // Environment variables injected by the caller, mirroring the -e option of 010 Editor
            case "GetEnv" -> args.isEmpty() ? "" : environment.getOrDefault(text(args.get(0)), "");
            case "SetEnv" -> {
                if (args.size() >= 2) {
                    environment.put(text(args.get(0)), text(args.get(1)));
                }
                yield 1L;
            }
            case "SPrintf" -> throw BtParseException.at(line,
                "SPrintf needs the destination variable, it cannot be evaluated as a plain call");
            default -> {
                BtFunctionDef function = functions.get(name);
                if (function == null) {
                    throw BtParseException.at(line, "Unsupported function: " + name);
                }
                yield invokeFunction(function, args, line);
            }
        };
    }

    /**
     * {@code SPrintf(s, format, ...)}: the string variant writes its result into the variable named
     * by the first argument, which is why it cannot go through the ordinary call path where all
     * arguments are already reduced to values.
     *
     * @param args unevaluated arguments, the first one must be the destination variable
     * @return the number of characters written, like the C function
     */
    Object sprintf(List<BtExpr> args, int line) {
        if (args.size() < 2) {
            throw BtParseException.at(line, "SPrintf requires a destination and a format string");
        }
        if (!(args.get(0) instanceof BtExpr.Ident target)) {
            throw BtParseException.at(line, "SPrintf destination must be a string variable");
        }
        Object formatValue = args.get(1).eval(this);
        String format = formatValue == null ? "" : String.valueOf(formatValue);
        Object[] values = new Object[Math.max(args.size() - 2, 0)];
        for (int i = 0; i < values.length; i++) {
            values[i] = args.get(i + 2).eval(this);
        }
        String text = BtPrintf.format(format, values);
        assign(target.name, text);
        return (long) text.length();
    }

    /**
     * Execute a function declared by the template.
     * <p>Parameters and locals live in a frame of their own, so helper variables never appear in the
     * decoded result, and the frame is popped on every exit path including {@code return} and
     * exceptions thrown by a malformed template.</p>
     */
    Object invokeFunction(BtFunctionDef function, List<Object> args, int line) {
        if (++callDepth > MAX_CALL_DEPTH) {
            callDepth--;
            throw BtParseException.at(line, "Function call depth exceeded " + MAX_CALL_DEPTH
                + " while calling " + function.name + " (recursive template function?)");
        }
        BtStructValue frame = new BtStructValue();
        for (int i = 0; i < function.params.size(); i++) {
            BtFunctionDef.Param param = function.params.get(i);
            Object value = i < args.size() ? args.get(i) : null;
            if (value == null) {
                value = defaultValue(param.type());
            }
            if (param.name() != null) {
                frame.declare(param.name(), value, value);
                frame.declareType(param.name(), param.type());
            }
        }
        scopes.add(new Scope(null, frame, currentStructBase()));
        try {
            function.body.exec(this);
            return null;
        } catch (ReturnSignal signal) {
            return signal.value;
        } finally {
            scopes.remove(scopes.size() - 1);
            callDepth--;
        }
    }

    /**
     * Apply a {@code <read=...>} formatter. A function that the template never declared keeps the
     * default rendering and records a message instead of failing the decode, because templates often
     * point at helpers that live in an include this decoder could not resolve.
     */
    private Object applyReadFunction(String name, Object value, Object fallback, int line) {
        BtFunctionDef function = functions.get(name);
        if (function == null) {
            log("read=" + name + " is not defined by the template, keeping the default display");
            return fallback;
        }
        Object formatted = invokeFunction(function, Collections.singletonList(value), line);
        return formatted == null ? fallback : formatted;
    }

    // ------------------------------------------------------------------
    // Declarations
    // ------------------------------------------------------------------

    void declare(BtStmt.Declaration declaration) {
        BtStructValue scope = current();
        Scope scopeInfo = scopes.isEmpty() ? null : scopes.get(scopes.size() - 1);
        BtAttributes attributes = declaration.attributes;

        boolean unionMember = scopeInfo != null && scopeInfo.isUnion();
        if (unionMember) {
            reader.seek(scopeInfo.unionBase);
        }

        // pos= / localpos= read the field from an explicit offset and restore the cursor afterwards
        Long explicitPosition = attributes.absolutePosition(this);
        if (explicitPosition == null) {
            explicitPosition = attributes.localPosition(this);
        }
        int savedPosition = -1;
        if (explicitPosition != null) {
            savedPosition = reader.position();
            reader.seek((int) Math.min(Math.max(explicitPosition, 0), reader.length()));
        }

        int start = reader.position();
        Object value = readValue(declaration);
        int dimensions = declaration.arraySizes.size() + declaration.type.fixedDims.size();
        Object display = declaration.local
            ? value
            : displayValue(declaration.type, value, dimensions, attributes);
        // <read=Function> renders the field through a template function and wins over format= and
        // enum names, exactly like the 010 Editor attribute; a typedef may supply the reader too
        String readFunction = declaration.local ? null : attributes.readFunction();
        if (readFunction == null && !declaration.local) {
            readFunction = declaration.type.readFunction;
        }
        if (readFunction != null) {
            display = applyReadFunction(readFunction, value, display, declaration.line);
        }

        // hidden=true keeps the value usable in expressions but out of the result tree.
        // The alias from name="..." only renames the output key, expressions keep the declared name.
        if (attributes.hidden(this)) {
            if (declaration.local) {
                scope.declareLocal(declaration.name, value, display);
            } else {
                scope.setRaw(declaration.name, value);
            }
        } else if (declaration.local) {
            scope.declareLocal(declaration.name, declaration.outputName(), value, display);
        } else {
            scope.declare(declaration.name, declaration.outputName(), value, display);
        }
        // Comparisons against this member must follow the signedness and width it was read with.
        // Arrays and structs keep the element type: only scalar numbers are coerced anyway.
        scope.declareType(declaration.name, declaration.type);

        if (explicitPosition != null) {
            reader.seek(savedPosition);
        }

        if (unionMember) {
            scopeInfo.unionSize = Math.max(scopeInfo.unionSize, reader.position() - start);
            reader.seek(start);
        }
    }

    private Object readValue(BtStmt.Declaration declaration) {
        BtType type = declaration.type;
        if (declaration.local) {
            return declaration.initializer != null ? declaration.initializer.eval(this) : defaultValue(type);
        }
        if (declaration.bitWidth != null) {
            return readBitfield(declaration);
        }
        if (!declaration.arraySizes.isEmpty()) {
            return readArray(declaration, 0);
        }
        if (type.isStruct()) {
            return readStruct(declaration, type);
        }
        if (!type.fixedDims.isEmpty()) {
            return readFixedArray(declaration, 0);
        }
        return readScalar(type);
    }

    private Object readArray(BtStmt.Declaration declaration, int dimension) {
        int size = clamp(declaration.arraySizes.get(dimension).evalLong(this));
        boolean lastDimension = dimension + 1 >= declaration.arraySizes.size();
        BtType type = declaration.type;

        if (lastDimension) {
            if (type.fixedDims.isEmpty()) {
                if (type.isCharType() && textForCharArray) {
                    return readCharArray(size);
                }
                List<Object> values = new ArrayList<>(Math.min(size, 1024));
                for (int i = 0; i < size; i++) {
                    values.add(type.isStruct() ? readStruct(declaration, type) : readScalar(type));
                }
                return values;
            }
            List<Object> values = new ArrayList<>(Math.min(size, 1024));
            for (int i = 0; i < size; i++) {
                values.add(readFixedArray(declaration, 0));
            }
            return values;
        }

        List<Object> values = new ArrayList<>(Math.min(size, 1024));
        for (int i = 0; i < size; i++) {
            values.add(readArray(declaration, dimension + 1));
        }
        return values;
    }

    /** Array dimensions contributed by a typedef, for example {@code typedef char myString[15];}. */
    private Object readFixedArray(BtStmt.Declaration declaration, int dimension) {
        List<Long> dims = declaration.type.fixedDims;
        int size = clamp(dims.get(dimension));
        boolean lastDimension = dimension + 1 >= dims.size();
        BtType type = declaration.type;

        if (lastDimension && type.isCharType() && textForCharArray) {
            return readCharArray(size);
        }
        List<Object> values = new ArrayList<>(Math.min(size, 1024));
        for (int i = 0; i < size; i++) {
            if (lastDimension) {
                values.add(type.isStruct() ? readStruct(declaration, type) : readScalar(type));
            } else {
                values.add(readFixedArray(declaration, dimension + 1));
            }
        }
        return values;
    }

    private static int clamp(long size) {
        return (int) Math.max(0L, Math.min(size, MAX_ARRAY_ELEMENTS));
    }

    /**
     * A {@code char[]} member is a string in 010 Editor: it ends at the first null byte and trailing
     * terminators are dropped. Bytes are mapped through ASCII rather than UTF-8 because a template
     * character is a single byte, so a value such as {@code 0xB5} must not be decoded as the start of
     * a multi-byte sequence.
     */
    private Object readCharArray(int size) {
        int available = Math.min(size, reader.remaining());
        byte[] bytes = reader.readBytes(available);
        int end = bytes.length;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == 0) {
                end = i;
                break;
            }
        }
        if (end == 0) {
            return "";
        }
        return asciiString(bytes, end);
    }

    /** Map bytes to characters one to one, keeping bytes above 0x7F as their Latin-1 character. */
    private static String asciiString(byte[] bytes, int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append((char) (bytes[i] & 0xFF));
        }
        return sb.toString();
    }

    private Object readScalar(BtType type) {
        return switch (type.kind) {
            case CHAR -> {
                if (type.size == 1) {
                    yield (long) reader.readUByteOrEof();
                }
                yield reader.readInteger(type.size, false);
            }
            case INT -> reader.readInteger(type.size, type.signed);
            case FLOAT -> reader.readFloat(type.size);
            case STRING -> reader.readCString(-1);
            case WSTRING -> reader.readWString(-1);
            default -> null;
        };
    }

    private Object readBitfield(BtStmt.Declaration declaration) {
        int width = (int) declaration.bitWidth.evalLong(this);
        if (width <= 0) {
            return 0L;
        }
        int typeSize = Math.max(declaration.type.size, 1);
        long value = reader.readBitfield(width, typeSize);
        // Sign extend when the declared type is signed and the top bit of the field is set
        if (declaration.type.signed && width < 64 && (value & (1L << (width - 1))) != 0) {
            value |= -1L << width;
        }
        return value;
    }

    private BtStructValue readStruct(BtStmt.Declaration declaration, BtType type) {
        BtStructDef definition = type.structDef;
        int start = reader.position();
        BtStructValue value = new BtStructValue();
        Scope scope = new Scope(definition, value, start);

        // Struct arguments are evaluated in the enclosing scope
        List<String> params = definition.params();
        for (int i = 0; i < params.size(); i++) {
            BtExpr arg = i < declaration.structArgs.size() ? declaration.structArgs.get(i) : null;
            Object argValue = arg == null ? null : arg.eval(this);
            scope.value.declare(params.get(i), argValue, argValue);
        }

        scopes.add(scope);
        try {
            definition.body().exec(this);
        } finally {
            scopes.remove(scopes.size() - 1);
        }

        if (definition.isUnion()) {
            // Every member starts at the same offset and the union spans the largest member
            reader.seek(start);
            reader.skip(scope.unionSize);
        }
        return scope.value;
    }

    /**
     * Convert a raw value into the value written to the result tree. Enum members are replaced by
     * their symbolic name, printable {@code char} members by a one character string, and integers are
     * rendered according to the {@code format} attribute or the current {@code DisplayFormat*}.
     */
    private Object displayValue(BtType type, Object value, int arrayDimensions, BtAttributes attributes) {
        if (value == null) {
            return null;
        }
        if (arrayDimensions > 0 || value instanceof List) {
            if (value instanceof String) {
                return value;
            }
            if (value instanceof List<?> list) {
                List<Object> converted = new ArrayList<>(list.size());
                int remaining = Math.max(arrayDimensions - 1, 0);
                for (Object item : list) {
                    converted.add(displayValue(type, item, remaining, attributes));
                }
                return converted;
            }
            return value;
        }
        if (type.enumDef != null && enumNames && value instanceof Number) {
            String symbolic = type.enumDef.symbolicName(((Number) value).longValue());
            return symbolic != null ? symbolic : ((Number) value).longValue();
        }
        // A template character is always rendered as the character it holds, wchar_t included
        if (type.isCharacter() && value instanceof Number) {
            return charText(((Number) value).intValue(), type.size);
        }
        // format=hex / octal / binary render integers as text; the raw value stays numeric. The
        // declared width is passed along so the digits cover the whole field: 0x01, not 0x1
        if (value instanceof Long longValue) {
            BtFormat format = attributes == null ? BtFormat.DEFAULT : attributes.format();
            if (format.isPlainNumber()) {
                format = displayFormat;
            }
            if (!format.isPlainNumber()) {
                return format.format(longValue, type.size);
            }
        } else if (value instanceof Double doubleValue) {
            BtFormat format = attributes == null ? BtFormat.DEFAULT : attributes.format();
            if (!format.isPlainNumber()) {
                // A floating point value has no meaningful bit width here, so no padding
                return format.format((long) doubleValue.doubleValue(), 0);
            }
        }
        return value;
    }

    /**
     * Render a character value as text. A 1-byte {@code char} comes from a signed read, so
     * {@code 0xFF} arrives as {@code -1} and must be masked back to a byte; a {@code wchar_t} keeps
     * its full 16 bits.
     */
    private static String charText(int value, int size) {
        return String.valueOf((char) (size >= 2 ? value & 0xFFFF : value & 0xFF));
    }

    private Object defaultValue(BtType type) {
        return switch (type.kind) {
            case FLOAT -> 0d;
            case STRING, WSTRING -> "";
            case STRUCT -> new BtStructValue();
            default -> 0L;
        };
    }

    static final class BreakSignal extends RuntimeException {

        BreakSignal() {
            super(null, null, false, false);
        }
    }

    static final class ContinueSignal extends RuntimeException {

        ContinueSignal() {
            super(null, null, false, false);
        }
    }

    static final class ReturnSignal extends RuntimeException {

        final Object value;

        ReturnSignal(Object value) {
            super(null, null, false, false);
            this.value = value;
        }
    }
}
