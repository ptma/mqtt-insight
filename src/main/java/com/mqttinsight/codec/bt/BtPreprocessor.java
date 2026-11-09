package com.mqttinsight.codec.bt;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.io.IORuntimeException;

import java.io.File;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Preprocessor for 010 Editor binary templates.
 * <p>Supports {@code #include}, {@code #define} (object-like and function-like),
 * {@code #undef}, {@code #ifdef}, {@code #ifndef}, {@code #if}, {@code #elif},
 * {@code #else} and {@code #endif}. Other directives such as {@code #pragma} are ignored.
 * Macro expansion happens on the token stream so that {@code #define} constants can be used
 * inside array declarations.</p>
 *
 * @author ptma
 */
final class BtPreprocessor {

    private static final int MAX_INCLUDE_DEPTH = 16;
    private static final int MAX_MACRO_EXPANSION_ROUNDS = 16;
    private static final Pattern DEFINED_BRACKET = Pattern.compile("defined\\s*\\(([^)]*)\\)");
    private static final Pattern DEFINED_PLAIN = Pattern.compile("defined\\s+([A-Za-z_$][A-Za-z0-9_$]*)");

    private final Map<String, List<BtToken>> macros = new HashMap<>();
    private final Map<String, List<String>> macroParams = new HashMap<>();
    private final Set<String> includedFiles = new HashSet<>();

    private BtPreprocessor() {
    }

    /**
     * Preprocess the given template text and return the resulting token stream.
     *
     * @param source   template source
     * @param fileName file name used in error messages
     * @param baseDir  directory used to resolve {@code #include}, may be {@code null}
     */
    static List<BtToken> preprocess(String source, String fileName, File baseDir) {
        BtPreprocessor preprocessor = new BtPreprocessor();
        StringBuilder out = new StringBuilder(source.length() + 256);
        preprocessor.run(source, fileName, baseDir, out, new ArrayDeque<>(), 0);
        return preprocessor.expandMacros(new BtLexer(out.toString(), fileName).tokenize());
    }

    private void run(String source, String fileName, File baseDir, StringBuilder out,
                     Deque<String> includeStack, int depth) {
        if (depth > MAX_INCLUDE_DEPTH) {
            throw new BtParseException("Too many nested #include directives in " + fileName);
        }
        String[] lines = source.split("\\r\\n|\\r|\\n", -1);

        // Each frame: [current branch active, some branch already taken]
        Deque<boolean[]> conditions = new ArrayDeque<>();
        boolean active = true;

        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (!trimmed.startsWith("#")) {
                out.append(active ? rawLine : "").append('\n');
                continue;
            }

            int space = indexOfWhitespace(trimmed);
            String directive = (space < 0 ? trimmed.substring(1) : trimmed.substring(1, space)).trim();
            String rest = space < 0 ? "" : trimmed.substring(space).trim();

            switch (directive) {
                case "include":
                    if (active) {
                        handleInclude(rest, baseDir, out, includeStack, depth);
                    }
                    out.append('\n');
                    break;
                case "define":
                    if (active) {
                        define(rest);
                    }
                    out.append('\n');
                    break;
                case "undef":
                    if (active) {
                        macros.remove(rest);
                        macroParams.remove(rest);
                    }
                    out.append('\n');
                    break;
                case "ifdef":
                case "ifndef": {
                    boolean defined = macros.containsKey(rest);
                    boolean value = directive.equals("ifdef") == defined;
                    conditions.push(new boolean[]{value, value});
                    active = active && value;
                    out.append('\n');
                    break;
                }
                case "if": {
                    boolean value = evaluateCondition(rest);
                    conditions.push(new boolean[]{value, value});
                    active = active && value;
                    out.append('\n');
                    break;
                }
                case "elif": {
                    boolean[] state = conditions.peek();
                    if (state == null) {
                        throw new BtParseException("#elif without #if in " + fileName);
                    }
                    if (state[1]) {
                        state[0] = false;
                    } else {
                        boolean value = evaluateCondition(rest);
                        state[0] = value;
                        state[1] = value;
                    }
                    active = outerConditionsActive(conditions) && state[0];
                    out.append('\n');
                    break;
                }
                case "else": {
                    boolean[] state = conditions.peek();
                    if (state == null) {
                        throw new BtParseException("#else without #if in " + fileName);
                    }
                    state[0] = !state[1];
                    state[1] = true;
                    active = outerConditionsActive(conditions) && state[0];
                    out.append('\n');
                    break;
                }
                case "endif": {
                    if (conditions.isEmpty()) {
                        throw new BtParseException("#endif without #if in " + fileName);
                    }
                    conditions.pop();
                    active = outerConditionsActive(conditions);
                    out.append('\n');
                    break;
                }
                default:
                    // #pragma, #error and unknown directives are ignored
                    out.append('\n');
                    break;
            }
        }

        if (!conditions.isEmpty()) {
            throw new BtParseException("Unterminated #if block in " + fileName);
        }
    }

    private boolean outerConditionsActive(Deque<boolean[]> conditions) {
        for (boolean[] state : conditions) {
            if (!state[0]) {
                return false;
            }
        }
        return true;
    }

    private void handleInclude(String rest, File baseDir, StringBuilder out,
                               Deque<String> includeStack, int depth) {
        String target = rest;
        if ((target.startsWith("\"") && target.endsWith("\""))
            || (target.startsWith("<") && target.endsWith(">"))) {
            target = target.substring(1, target.length() - 1);
        }
        target = substituteText(target);
        if (baseDir == null) {
            throw new BtParseException("Cannot resolve #include \"" + target + "\" without a base directory.");
        }
        File file = new File(target);
        if (!file.isAbsolute()) {
            file = new File(baseDir, target);
        }
        if (!file.exists()) {
            throw new BtParseException("Included file not found: " + file.getAbsolutePath());
        }
        String key = file.getAbsolutePath();
        if (includeStack.contains(key) || !includedFiles.add(key)) {
            // Skip include cycles and duplicate includes (acts like an include guard)
            return;
        }
        includeStack.push(key);
        try {
            String content = FileUtil.readUtf8String(file);
            run(content, file.getName(), file.getParentFile(), out, includeStack, depth + 1);
        } catch (IORuntimeException e) {
            throw new BtParseException("Failed to read included file " + file.getAbsolutePath(), e);
        } finally {
            includeStack.pop();
        }
    }

    private void define(String rest) {
        if (rest.isEmpty()) {
            return;
        }
        int i = 0;
        while (i < rest.length() && (Character.isLetterOrDigit(rest.charAt(i)) || rest.charAt(i) == '_' || rest.charAt(i) == '$')) {
            i++;
        }
        String name = rest.substring(0, i);
        if (name.isEmpty() || Character.isDigit(name.charAt(0))) {
            return;
        }
        String body = rest.substring(i);
        if (body.startsWith("(")) {
            // Function-like macro: remember parameter names so arguments can be substituted
            int close = body.indexOf(')');
            String rawParams = close > 0 ? body.substring(1, close) : "";
            String value = close > 0 ? body.substring(close + 1).trim() : "";
            List<String> params = new ArrayList<>();
            for (String param : rawParams.split(",")) {
                if (!param.trim().isEmpty()) {
                    params.add(param.trim());
                }
            }
            macroParams.put(name, params);
            macros.put(name, stripEof(new BtLexer(value, "<macro " + name + ">").tokenize()));
        } else {
            macroParams.remove(name);
            macros.put(name, stripEof(new BtLexer(body.trim(), "<macro " + name + ">").tokenize()));
        }
    }

    private boolean evaluateCondition(String expression) {
        String text = substituteText(expression);
        text = DEFINED_BRACKET.matcher(text).replaceAll("1");
        text = DEFINED_PLAIN.matcher(text).replaceAll("1");
        text = text.trim();
        if (text.isEmpty()) {
            return false;
        }
        try {
            List<BtToken> tokens = stripEof(new BtLexer(text, "<#if>").tokenize());
            if (tokens.isEmpty()) {
                return false;
            }
            // Evaluate the whole condition so that comparisons against hexadecimal or binary
            // constants (e.g. "#if VERSION >= 0x0200") behave like they do in 010 Editor.
            BtExpr expr = new BtParser(tokens).parseExpression();
            return BtExpr.asLong(expr.eval(new BtRuntime(new byte[0], true,
                Collections.emptyMap(), Collections.emptyMap()))) != 0;
        } catch (RuntimeException e) {
            return literalCondition(text);
        }
    }

    /**
     * Fallback for conditions the expression evaluator cannot handle: treat the first literal as the
     * condition, which keeps templates that only write {@code #if 1} / {@code #if 0} working.
     */
    private boolean literalCondition(String text) {
        try {
            List<BtToken> tokens = stripEof(new BtLexer(text, "<#if>").tokenize());
            if (tokens.isEmpty()) {
                return false;
            }
            return BtExpr.asLong(BtParser.parseNumber(tokens.get(0).text, tokens.get(0).line)) != 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Textual macro substitution used for {@code #include} targets and {@code #if} expressions.
     */
    private String substituteText(String text) {
        String result = text;
        for (Map.Entry<String, List<BtToken>> entry : macros.entrySet()) {
            if (macroParams.containsKey(entry.getKey()) || entry.getValue().isEmpty()) {
                continue;
            }
            StringBuilder replacement = new StringBuilder();
            for (BtToken token : entry.getValue()) {
                if (token.kind == BtToken.Kind.STRING) {
                    replacement.append('"').append(token.text).append('"');
                } else {
                    replacement.append(token.text);
                }
            }
            result = result.replaceAll("\\b" + Pattern.quote(entry.getKey()) + "\\b",
                Matcher.quoteReplacement(replacement.toString()));
        }
        return result;
    }

    /**
     * Expand macros on the token stream. Expansion is repeated so that a macro whose body refers to
     * another macro is resolved as well, which is what templates relying on nested
     * {@code #define} constants expect.
     */
    private List<BtToken> expandMacros(List<BtToken> tokens) {
        List<BtToken> current = tokens;
        for (int round = 0; round < MAX_MACRO_EXPANSION_ROUNDS; round++) {
            List<BtToken> expanded = expandOnce(current);
            if (!changed(current, expanded)) {
                return expanded;
            }
            current = expanded;
        }
        return current;
    }

    private static boolean changed(List<BtToken> before, List<BtToken> after) {
        if (before.size() != after.size()) {
            return true;
        }
        for (int i = 0; i < before.size(); i++) {
            BtToken a = before.get(i);
            BtToken b = after.get(i);
            if (a.kind != b.kind || !a.text.equals(b.text)) {
                return true;
            }
        }
        return false;
    }

    private List<BtToken> expandOnce(List<BtToken> tokens) {
        List<BtToken> result = new ArrayList<>(tokens.size());
        for (int i = 0; i < tokens.size(); i++) {
            BtToken token = tokens.get(i);
            if (token.kind != BtToken.Kind.IDENT || !macros.containsKey(token.text)) {
                result.add(token);
                continue;
            }
            List<BtToken> body = macros.get(token.text);
            List<String> params = macroParams.get(token.text);
            if (params == null) {
                result.addAll(relocate(body, token.line));
                continue;
            }
            if (i + 1 >= tokens.size() || !tokens.get(i + 1).isOp("(")) {
                result.add(token);
                continue;
            }
            List<List<BtToken>> args = new ArrayList<>();
            List<BtToken> current = new ArrayList<>();
            int depth = 0;
            int j = i + 2;
            boolean closed = false;
            for (; j < tokens.size(); j++) {
                BtToken t = tokens.get(j);
                if (t.isOp("(")) {
                    depth++;
                } else if (t.isOp(")")) {
                    if (depth == 0) {
                        args.add(current);
                        closed = true;
                        break;
                    }
                    depth--;
                } else if (t.isOp(",") && depth == 0) {
                    args.add(current);
                    current = new ArrayList<>();
                    continue;
                }
                current.add(t);
            }
            if (!closed) {
                result.add(token);
                continue;
            }
            i = j;
            List<BtToken> expanded = new ArrayList<>();
            for (BtToken t : body) {
                int index = t.kind == BtToken.Kind.IDENT ? params.indexOf(t.text) : -1;
                if (index >= 0) {
                    if (index < args.size()) {
                        expanded.addAll(args.get(index));
                    }
                } else {
                    expanded.add(new BtToken(t.kind, t.text, token.line));
                }
            }
            result.addAll(expanded);
        }
        return result;
    }

    private static List<BtToken> relocate(List<BtToken> tokens, int line) {
        List<BtToken> copy = new ArrayList<>(tokens.size());
        for (BtToken t : tokens) {
            copy.add(new BtToken(t.kind, t.text, line));
        }
        return copy;
    }

    private static List<BtToken> stripEof(List<BtToken> tokens) {
        List<BtToken> copy = new ArrayList<>(tokens.size());
        for (BtToken t : tokens) {
            if (t.kind != BtToken.Kind.EOF) {
                copy.add(t);
            }
        }
        return copy;
    }

    private static int indexOfWhitespace(String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ' || c == '\t') {
                return i;
            }
        }
        return -1;
    }
}
