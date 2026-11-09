package com.mqttinsight.codec.bt;

import java.util.ArrayList;
import java.util.List;

/**
 * Lexer for 010 Editor binary templates.
 * <p>
 * Produces a flat token list. Comments are dropped, line numbers are preserved for
 * error reporting. Both CR, LF and CRLF line endings are supported because templates
 * coming from the 010 Editor repository frequently use CR only.
 *
 * @author ptma
 */
final class BtLexer {

    private static final String[] OPERATORS_3 = {"<<=", ">>="};
    private static final String[] OPERATORS_2 = {
        "==", "!=", "<=", ">=", "&&", "||", "<<", ">>", "++", "--",
        "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "->", "::"
    };
    private static final String OPERATORS_1 = "+-*/%=<>!&|^~?:;,.()[]{}";

    private final String source;
    private final String fileName;
    private int pos;
    private int line = 1;

    BtLexer(String source, String fileName) {
        this.source = source;
        this.fileName = fileName;
    }

    List<BtToken> tokenize() {
        List<BtToken> tokens = new ArrayList<>();
        while (true) {
            skipWhitespaceAndComments();
            if (pos >= source.length()) {
                tokens.add(new BtToken(BtToken.Kind.EOF, "", line));
                return tokens;
            }
            char c = source.charAt(pos);
            if (isIdentStart(c)) {
                tokens.add(readIdentifier());
            } else if (Character.isDigit(c) || (c == '.' && pos + 1 < source.length() && Character.isDigit(source.charAt(pos + 1)))) {
                tokens.add(readNumber());
            } else if (c == '"') {
                tokens.add(readQuoted('"', BtToken.Kind.STRING));
            } else if (c == '\'') {
                tokens.add(readQuoted('\'', BtToken.Kind.CHAR));
            } else {
                tokens.add(readOperator());
            }
        }
    }

    private void skipWhitespaceAndComments() {
        while (pos < source.length()) {
            char c = source.charAt(pos);
            if (c == '\r') {
                pos++;
                if (pos < source.length() && source.charAt(pos) == '\n') {
                    pos++;
                }
                line++;
            } else if (c == '\n') {
                pos++;
                line++;
            } else if (c == ' ' || c == '\t' || c == '\f' || c == 0x0B) {
                pos++;
            } else if (c == '/' && pos + 1 < source.length() && source.charAt(pos + 1) == '/') {
                while (pos < source.length() && source.charAt(pos) != '\n' && source.charAt(pos) != '\r') {
                    pos++;
                }
            } else if (c == '/' && pos + 1 < source.length() && source.charAt(pos + 1) == '*') {
                pos += 2;
                while (pos < source.length()) {
                    if (source.charAt(pos) == '*' && pos + 1 < source.length() && source.charAt(pos + 1) == '/') {
                        pos += 2;
                        break;
                    }
                    if (source.charAt(pos) == '\n') {
                        line++;
                    }
                    pos++;
                }
            } else {
                return;
            }
        }
    }

    private BtToken readIdentifier() {
        int start = pos;
        while (pos < source.length() && isIdentPart(source.charAt(pos))) {
            pos++;
        }
        return new BtToken(BtToken.Kind.IDENT, source.substring(start, pos), line);
    }

    private BtToken readNumber() {
        int start = pos;
        boolean floating = false;
        if (source.charAt(pos) == '0' && pos + 1 < source.length()
            && (source.charAt(pos + 1) == 'x' || source.charAt(pos + 1) == 'X')) {
            pos += 2;
            while (pos < source.length() && isHexDigit(source.charAt(pos))) {
                pos++;
            }
        } else if (source.charAt(pos) == '0' && pos + 1 < source.length()
            && (source.charAt(pos + 1) == 'b' || source.charAt(pos + 1) == 'B')) {
            pos += 2;
            while (pos < source.length() && (source.charAt(pos) == '0' || source.charAt(pos) == '1')) {
                pos++;
            }
        } else {
            while (pos < source.length() && Character.isDigit(source.charAt(pos))) {
                pos++;
            }
            if (pos < source.length() && source.charAt(pos) == '.') {
                floating = true;
                do {
                  pos++;
                } while (pos < source.length() && Character.isDigit(source.charAt(pos)));
            }
            if (pos < source.length() && (source.charAt(pos) == 'e' || source.charAt(pos) == 'E')) {
                int save = pos;
                pos++;
                if (pos < source.length() && (source.charAt(pos) == '+' || source.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos < source.length() && Character.isDigit(source.charAt(pos))) {
                    floating = true;
                    while (pos < source.length() && Character.isDigit(source.charAt(pos))) {
                        pos++;
                    }
                } else {
                    pos = save;
                }
            }
        }
        // Integer / float suffixes
        while (pos < source.length()) {
            char c = Character.toLowerCase(source.charAt(pos));
            if (c == 'u' || c == 'l' || c == 'i') {
                pos++;
            } else if (c == 'f' && !floating) {
                pos++;
            } else if (c == 'f') {
                pos++;
            } else {
                break;
            }
        }
        return new BtToken(BtToken.Kind.NUMBER, source.substring(start, pos), line);
    }

    private BtToken readQuoted(char quote, BtToken.Kind kind) {
        int startLine = line;
        pos++; // opening quote
        StringBuilder sb = new StringBuilder();
        while (pos < source.length()) {
            char c = source.charAt(pos);
            if (c == quote) {
                pos++;
                break;
            }
            if (c == '\n' || c == '\r') {
                // Unterminated literal; stop at end of line
                break;
            }
            if (c == '\\' && pos + 1 < source.length()) {
                pos++;
                char e = source.charAt(pos);
                switch (e) {
                    case 'n':
                        sb.append('\n');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    case '0':
                        sb.append('\0');
                        break;
                    case 'a':
                        sb.append('\u0007');
                        break;
                    case 'b':
                        sb.append('\b');
                        break;
                    case 'f':
                        sb.append('\f');
                        break;
                    case 'v':
                        sb.append('\u000B');
                        break;
                    case 'x': {
                        int value = 0;
                        int digits = 0;
                        pos++;
                        while (pos < source.length() && digits < 2 && isHexDigit(source.charAt(pos))) {
                            value = value * 16 + Character.digit(source.charAt(pos), 16);
                            pos++;
                            digits++;
                        }
                        pos--;
                        sb.append((char) value);
                        break;
                    }
                    default:
                        sb.append(e);
                        break;
                }
                pos++;
                continue;
            }
            sb.append(c);
            pos++;
        }
        return new BtToken(kind, sb.toString(), startLine);
    }

    private BtToken readOperator() {
        for (String op : OPERATORS_3) {
            if (source.startsWith(op, pos)) {
                pos += op.length();
                return new BtToken(BtToken.Kind.OP, op, line);
            }
        }
        for (String op : OPERATORS_2) {
            if (source.startsWith(op, pos)) {
                pos += op.length();
                return new BtToken(BtToken.Kind.OP, op, line);
            }
        }
        char c = source.charAt(pos);
        if (OPERATORS_1.indexOf(c) >= 0) {
            pos++;
            return new BtToken(BtToken.Kind.OP, String.valueOf(c), line);
        }
        throw BtParseException.at(line, "Unexpected character '" + c + "' in " + fileName);
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isHexDigit(char c) {
        return Character.digit(c, 16) >= 0;
    }
}
