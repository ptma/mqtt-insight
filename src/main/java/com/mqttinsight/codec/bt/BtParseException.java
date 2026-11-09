package com.mqttinsight.codec.bt;

/**
 * Thrown when a binary template cannot be parsed or executed.
 *
 * @author ptma
 */
public class BtParseException extends RuntimeException {

    public BtParseException(String message) {
        super(message);
    }

    public BtParseException(String message, Throwable cause) {
        super(message, cause);
    }

    static BtParseException at(int line, String message) {
        return new BtParseException("Template error at line " + line + ": " + message);
    }
}
