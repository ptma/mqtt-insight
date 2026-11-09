package com.mqttinsight.codec.bt;

/**
 * A lexical token of a 010 Editor binary template.
 *
 * @author ptma
 */
final class BtToken {

    enum Kind {
        IDENT, NUMBER, STRING, CHAR, OP, EOF
    }

    final Kind kind;
    final String text;
    final int line;

    BtToken(Kind kind, String text, int line) {
        this.kind = kind;
        this.text = text;
        this.line = line;
    }

    boolean isOp(String op) {
        return kind == Kind.OP && text.equals(op);
    }

    boolean isIdent(String ident) {
        return kind == Kind.IDENT && text.equals(ident);
    }

    @Override
    public String toString() {
        return kind == Kind.EOF ? "<EOF>" : text;
    }
}
