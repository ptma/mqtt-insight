package com.mqttinsight.codec.bt;

import java.util.Collections;
import java.util.List;

/**
 * Descriptor of a 010 Editor template data type.
 *
 * @author ptma
 */
final class BtType {

    enum Kind {
        /** Signed or unsigned integer. */
        INT,
        /** 16/32/64 bit floating point number. */
        FLOAT,
        /** Single character, rendered as an ASCII character. */
        CHAR,
        /** Null terminated string type. */
        STRING,
        /** Wide (UTF-16) null terminated string type. */
        WSTRING,
        /** Structure or union. */
        STRUCT,
        /** No value at all. */
        VOID
    }

    private static final BtType INT8 = new BtType(Kind.INT, 1, true, null, null, Collections.emptyList());
    private static final BtType UINT8 = new BtType(Kind.INT, 1, false, null, null, Collections.emptyList());
    private static final BtType INT16 = new BtType(Kind.INT, 2, true, null, null, Collections.emptyList());
    private static final BtType UINT16 = new BtType(Kind.INT, 2, false, null, null, Collections.emptyList());
    private static final BtType INT32 = new BtType(Kind.INT, 4, true, null, null, Collections.emptyList());
    private static final BtType UINT32 = new BtType(Kind.INT, 4, false, null, null, Collections.emptyList());
    private static final BtType INT64 = new BtType(Kind.INT, 8, true, null, null, Collections.emptyList());
    private static final BtType UINT64 = new BtType(Kind.INT, 8, false, null, null, Collections.emptyList());
    private static final BtType FLOAT32 = new BtType(Kind.FLOAT, 4, true, null, null, Collections.emptyList());
    private static final BtType FLOAT64 = new BtType(Kind.FLOAT, 8, true, null, null, Collections.emptyList());
    private static final BtType FLOAT16 = new BtType(Kind.FLOAT, 2, true, null, null, Collections.emptyList());
    private static final BtType CHAR = new BtType(Kind.CHAR, 1, true, null, null, Collections.emptyList());
    private static final BtType WCHAR = new BtType(Kind.CHAR, 2, false, null, null, Collections.emptyList());
    private static final BtType STRING = new BtType(Kind.STRING, 0, true, null, null, Collections.emptyList());
    private static final BtType WSTRING = new BtType(Kind.WSTRING, 0, true, null, null, Collections.emptyList());
    private static final BtType VOID = new BtType(Kind.VOID, 0, true, null, null, Collections.emptyList());

    final Kind kind;
    final int size;
    final boolean signed;
    final BtStructDef structDef;
    final BtEnumDef enumDef;
    /** Array dimensions declared by a typedef, for example {@code typedef char myString[15];}. */
    final List<Long> fixedDims;
    /**
     * Formatter attached to the type itself, from
     * {@code typedef struct { ... } SCALED <read=DivideBy100>;}. Every field declared with that
     * typedef is rendered through the function unless it names a reader of its own.
     */
    final String readFunction;

    private BtType(Kind kind, int size, boolean signed, BtStructDef structDef, BtEnumDef enumDef,
                   List<Long> fixedDims, String readFunction) {
        this.kind = kind;
        this.size = size;
        this.signed = signed;
        this.structDef = structDef;
        this.enumDef = enumDef;
        this.fixedDims = fixedDims;
        this.readFunction = readFunction;
    }

    private BtType(Kind kind, int size, boolean signed, BtStructDef structDef, BtEnumDef enumDef, List<Long> fixedDims) {
        this(kind, size, signed, structDef, enumDef, fixedDims, null);
    }

    static BtType ofStruct(BtStructDef structDef) {
        return new BtType(Kind.STRUCT, 0, true, structDef, null, Collections.emptyList());
    }

    static BtType ofEnum(BtEnumDef enumDef, BtType baseType) {
        return new BtType(Kind.INT, baseType.size, baseType.signed, null, enumDef,
            Collections.emptyList(), baseType.readFunction);
    }

    BtType withFixedDims(List<Long> dims) {
        return new BtType(kind, size, signed, structDef, enumDef, dims, readFunction);
    }

    BtType withoutEnum() {
        return new BtType(kind, size, signed, structDef, null, fixedDims, readFunction);
    }

    /** Same type with a {@code read} formatter from a typedef attribute list. */
    BtType withReadFunction(String readFunction) {
        if (readFunction == null || readFunction.equals(this.readFunction)) {
            return this;
        }
        return new BtType(kind, size, signed, structDef, enumDef, fixedDims, readFunction);
    }

    boolean isFloatingPoint() {
        return kind == Kind.FLOAT;
    }

    /** Integer types and characters are compared as numbers. */
    boolean isInteger() {
        return kind == Kind.INT || kind == Kind.CHAR;
    }

    /**
     * Reinterpret a value through this type, the way a cast would: keep only the bits the type can
     * hold and sign extend when it is signed.
     * <p>This keeps comparisons consistent with the declared type. A {@code byte tag} holding
     * {@code 0xC6} is read as {@code -58}, so comparing it against the literal {@code 0xC6} only
     * succeeds when the literal is read through the same type instead of as {@code 198}.</p>
     */
    long coerce(long value) {
        if (!isInteger() || size <= 0 || size >= 8) {
            return value;
        }
        int bits = size * 8;
        long mask = (1L << bits) - 1;
        value &= mask;
        if (signed && (value & (1L << (bits - 1))) != 0) {
            value |= ~mask;
        }
        return value;
    }

    /**
     * Type two integer operands are compared with.
     * <p>A signed operand makes the whole comparison signed, so {@code uchar tag == -1} and
     * {@code byte tag == 0xFF} behave the way the template author expects instead of silently
     * turning {@code -1} into {@code 255}. The width is the wider of the two, so a negative value
     * never loses its sign to a truncation before the comparison.</p>
     *
     * @return the comparison type, or {@code null} when neither side declares an integer type
     */
    static BtType comparisonType(BtType left, BtType right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        BtType wider = right.size > left.size ? right : left;
        return wider.withSign(left.signed || right.signed);
    }

    boolean isStruct() {
        return kind == Kind.STRUCT;
    }

    /** 8-bit character type, the one that turns a {@code char[]} into a string. */
    boolean isCharType() {
        return kind == Kind.CHAR && size == 1;
    }

    /**
     * Any character type, including {@code wchar_t}. A scalar of such a type is rendered as a
     * character regardless of its width.
     */
    boolean isCharacter() {
        return kind == Kind.CHAR;
    }

    /**
     * Resolve a built-in type name, returning {@code null} when the name is not built-in.
     */
    static BtType builtin(String name) {
        return switch (name) {
            // `char` is the only 8-bit type rendered as an ASCII character, the rest stay numeric
            case "char", "CHAR" -> CHAR;
            case "byte", "BYTE", "int8", "INT8" -> INT8;
            case "uchar", "ubyte", "UCHAR", "UBYTE", "uint8", "UINT8" -> UINT8;
            case "short", "int16", "SHORT", "INT16" -> INT16;
            case "ushort", "uint16", "USHORT", "UINT16", "WORD" -> UINT16;
            case "int", "int32", "long", "INT", "INT32", "LONG" -> INT32;
            case "uint", "uint32", "ulong", "UINT", "UINT32", "ULONG", "DWORD" -> UINT32;
            case "int64", "quad", "QUAD", "INT64", "__int64" -> INT64;
            case "uint64", "uquad", "UQUAD", "UINT64", "QWORD", "__uint64" -> UINT64;
            case "float", "FLOAT" -> FLOAT32;
            case "double", "DOUBLE" -> FLOAT64;
            case "hfloat", "HFLOAT" -> FLOAT16;
            case "wchar_t", "WCHAR" -> WCHAR;
            case "string" -> STRING;
            case "wstring" -> WSTRING;
            case "time_t", "DOSTIME", "DOSDATE" -> UINT32;
            case "time64_t", "FILETIME", "OLETIME" -> UINT64;
            case "void" -> VOID;
            default -> null;
        };
    }

    static BtType int32() {
        return INT32;
    }

    /**
     * Promote this type to the same type with a different signedness, used for
     * {@code unsigned int} style declarations.
     */
    BtType withSign(boolean signed) {
        if ((kind != Kind.INT && kind != Kind.CHAR) || this.signed == signed) {
            return this;
        }
        return new BtType(kind, size, signed, structDef, enumDef, fixedDims, readFunction);
    }

    @Override
    public String toString() {
        if (kind == Kind.STRUCT) {
            return structDef == null ? "struct" : structDef.name();
        }
        if (enumDef != null) {
            return enumDef.name;
        }
        return kind.name().toLowerCase() + size * 8;
    }
}
