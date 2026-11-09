package com.mqttinsight.codec.bt;

/**
 * Sequential reader over the payload bytes with switchable endianness.
 *
 * @author ptma
 */
final class BtReader {

    private final byte[] data;
    private final int length;
    private int pos;
    private boolean littleEndian;

    /**
     * Bitfield state. 010 Editor packs consecutive bitfields of the same base type into one storage
     * unit and resets the bit position when the base type changes. The packing direction follows the
     * endianness (little endian packs right to left, big endian packs left to right) unless it was
     * set explicitly with {@code BitfieldLeftToRight()} or {@code BitfieldRightToLeft()}.
     */
    private long bitBuffer;
    private int bitCount;
    private int bitUsed;
    private int bitTypeSize;
    /** Direction captured for the current storage unit. */
    private boolean bitRightToLeft = true;
    /** {@code null} means "follow the current endianness". */
    private Boolean bitDirectionOverride;
    /** Padding enabled packs per base type, disabled keeps a continuous bit stream. */
    private boolean bitPadding = true;
    /** Absolute bit cursor, only used by unpadded packing. */
    private int bitCursor;
    private boolean unpaddedActive;

    BtReader(byte[] data, boolean littleEndian) {
        this.data = data == null ? new byte[0] : data;
        this.length = this.data.length;
        this.littleEndian = littleEndian;
    }

    void setLittleEndian(boolean littleEndian) {
        this.littleEndian = littleEndian;
        resetBitfield();
    }

    /** {@code BitfieldLeftToRight()} / {@code BitfieldRightToLeft()} override the packing direction. */
    void setBitfieldRightToLeft(boolean rightToLeft) {
        this.bitDirectionOverride = rightToLeft;
        resetBitfield();
    }

    /** {@code BitfieldEnablePadding()} keeps bits inside the base type, the default. */
    void setBitfieldPadding(boolean padding) {
        this.bitPadding = padding;
        resetBitfield();
    }

    private void resetBitfield() {
        bitBuffer = 0;
        bitCount = 0;
        bitUsed = 0;
        bitTypeSize = 0;
        unpaddedActive = false;
    }

    /**
     * Read a bitfield of the given width.
     * <p>With padding (the default) consecutive bitfields of the same base type share one storage
     * unit sized to the base type; the first member occupies either the least significant bits (right
     * to left, the little endian default) or the most significant bits (left to right, the big endian
     * default). Without padding the bits form one continuous stream.</p>
     *
     * @return the raw (unsigned) bits, right aligned
     */
    long readBitfield(int width, int typeSize) {
        if (width <= 0) {
            return 0L;
        }
        if (!bitPadding) {
            return readUnpaddedBitfield(width, typeSize);
        }
        if (bitTypeSize != typeSize || bitUsed + width > bitCount) {
            // Start a new storage unit
            bitBuffer = readRawInteger(typeSize, false);
            bitTypeSize = typeSize;
            bitCount = typeSize * 8;
            bitUsed = 0;
            bitRightToLeft = bitDirectionOverride != null ? bitDirectionOverride : littleEndian;
        }
        long value;
        if (bitRightToLeft) {
            value = (bitBuffer >>> bitUsed) & mask(width);
        } else {
            value = (bitBuffer >>> (bitCount - bitUsed - width)) & mask(width);
        }
        bitUsed += width;
        return value;
    }

    /**
     * Unpadded bitfields are read as a continuous bit stream; the cursor advances by width bits and
     * the result is right aligned. Bytes are fetched on demand so consecutive fields of different
     * base types keep sharing bits.
     */
    private long readUnpaddedBitfield(int width, int typeSize) {
        if (!unpaddedActive || bitTypeSize != typeSize) {
            // Entering unpadded mode or the base type changed: keep the cursor but restart buffering
            unpaddedActive = true;
            bitTypeSize = typeSize;
            bitBuffer = 0;
            bitCount = 0;
            bitUsed = 0;
        }
        boolean rightToLeft = bitDirectionOverride != null ? bitDirectionOverride : littleEndian;
        long value = 0;
        for (int i = 0; i < width; i++) {
            int bit = readBitsFromStream(1, rightToLeft);
            if (bit != 0) {
                int shift = rightToLeft ? i : width - 1 - i;
                value |= 1L << shift;
            }
        }
        return value;
    }

    /** Read {@code count} bits (1..8) from the continuous stream in the given direction. */
    private int readBitsFromStream(int count, boolean rightToLeft) {
        if (bitUsed >= bitCount) {
            bitBuffer = readRawInteger(1, false);
            bitCount = 8;
            bitUsed = 0;
        }
        int result = 0;
        for (int i = 0; i < count; i++) {
            if (bitUsed >= bitCount) {
                bitBuffer = readRawInteger(1, false);
                bitCount = 8;
                bitUsed = 0;
            }
            int bit;
            if (rightToLeft) {
                bit = (int) ((bitBuffer >>> bitUsed) & 1L);
            } else {
                bit = (int) ((bitBuffer >>> (bitCount - bitUsed - 1)) & 1L);
            }
            bitUsed++;
            result = (result << 1) | bit;
        }
        return result;
    }

    /** Current bit shift within the storage unit, as reported by {@code BitfieldGetCurrentShift()}. */
    int bitfieldShift() {
        if (!bitPadding) {
            return bitUsed;
        }
        return bitTypeSize == 0 ? 0 : bitUsed;
    }

    private static long mask(int width) {
        return width >= 64 ? -1L : (1L << width) - 1;
    }

    int position() {
        return pos;
    }

    int length() {
        return length;
    }

    int remaining() {
        return length - pos;
    }

    void seek(int position) {
        this.pos = Math.max(0, Math.min(position, length));
        resetBitfield();
    }

    void skip(int count) {
        this.pos = Math.min(pos + Math.max(count, 0), length);
        resetBitfield();
    }

    /** Read a single unsigned byte, returning -1 when the end of the payload is reached. */
    int readUByteOrEof() {
        resetBitfield();
        return pos < length ? data[pos++] & 0xFF : -1;
    }

    /**
     * Read one byte at an absolute offset without moving the cursor, backing the {@code ReadByte}
     * family of functions.
     */
    int peekByte(long address) {
        if (address < 0 || address >= length) {
            return -1;
        }
        return data[(int) address] & 0xFF;
    }

    /**
     * Read an integer at an absolute offset without moving the cursor. Used by {@code ReadShort},
     * {@code ReadInt} and friends so values can be inspected out of order.
     */
    long peekInteger(int size, boolean signed, long address) {
        int base = (int) Math.min(Math.max(address, 0), length);
        long value = 0;
        for (int i = 0; i < size; i++) {
            int index = base + i;
            long b = index < length ? data[index] & 0xFFL : 0L;
            int shift = littleEndian ? 8 * i : 8 * (size - 1 - i);
            value |= b << shift;
        }
        if (!signed) {
            return value;
        }
        return signExtend(value, size);
    }

    long readInteger(int size, boolean signed) {
        // A regular read ends the current bitfield packing unit
        resetBitfield();
        return readRawInteger(size, signed);
    }

    private long readRawInteger(int size, boolean signed) {
        if (size == 1) {
            int b = pos < length ? data[pos++] & 0xFF : 0;
            return signed ? (byte) b : b;
        }
        if (remaining() < size) {
            // Partial reads return what is available; the caller detects truncation via remaining()
            long value = 0;
            for (int i = 0; i < size; i++) {
                long b = pos < length ? data[pos++] & 0xFFL : 0L;
                int shift = littleEndian ? 8 * i : 8 * (size - 1 - i);
                value |= b << shift;
            }
            return signed ? signExtend(value, size) : value;
        }
        long value = 0;
        for (int i = 0; i < size; i++) {
            long b = data[pos + i] & 0xFFL;
            int shift = littleEndian ? 8 * i : 8 * (size - 1 - i);
            value |= b << shift;
        }
        pos += size;
        return signed ? signExtend(value, size) : value;
    }

    double readFloat(int size) {
        if (size == 2) {
            int bits = (int) readInteger(2, false);
            return halfToFloat(bits);
        }
        if (size == 4) {
            int bits = (int) readInteger(4, false);
            return Float.intBitsToFloat(bits);
        }
        long bits = readInteger(8, false);
        return Double.longBitsToDouble(bits);
    }

    /** Read {@code size} bytes as a raw array, padding with zero when the payload is exhausted. */
    byte[] readBytes(int size) {
        int count = Math.max(size, 0);
        byte[] result = new byte[count];
        int available = Math.min(count, remaining());
        if (available > 0) {
            System.arraycopy(data, pos, result, 0, available);
            pos += available;
        }
        return result;
    }

    /**
     * Read a null terminated string. The terminator is consumed but not included in the result.
     * Returns an empty string at the end of the payload.
     */
    String readCString(int maxLength) {
        StringBuilder sb = new StringBuilder();
        int limit = maxLength > 0 ? Math.min(maxLength, remaining()) : remaining();
        int read = 0;
        while (read < limit) {
            int b = data[pos++] & 0xFF;
            read++;
            if (b == 0) {
                return sb.toString();
            }
            sb.append((char) b);
        }
        return sb.toString();
    }

    /** Read a UTF-16 null terminated string using the current endianness. */
    String readWString(int maxChars) {
        StringBuilder sb = new StringBuilder();
        int limit = maxChars > 0 ? Math.min(maxChars, remaining() / 2) : remaining() / 2;
        for (int i = 0; i < limit; i++) {
            int ch = (int) readInteger(2, false);
            if (ch == 0) {
                return sb.toString();
            }
            sb.append((char) ch);
        }
        return sb.toString();
    }

    private static long signExtend(long value, int size) {
        if (size >= 8) {
            return value;
        }
        int shift = 64 - size * 8;
        return (value << shift) >> shift;
    }

    private static double halfToFloat(int bits) {
        int sign = (bits >> 15) & 0x1;
        int exponent = (bits >> 10) & 0x1F;
        int mantissa = bits & 0x3FF;
        double value;
        if (exponent == 0) {
            value = mantissa * Math.pow(2, -24);
        } else if (exponent == 0x1F) {
            value = mantissa == 0 ? Double.POSITIVE_INFINITY : Double.NaN;
        } else {
            value = (1 + mantissa / 1024.0) * Math.pow(2, exponent - 15);
        }
        return sign == 1 ? -value : value;
    }
}
