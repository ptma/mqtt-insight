package com.mqttinsight.codec.bt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Recursive descent parser for 010 Editor binary templates.
 * <p>Understands the subset of C used by templates: {@code typedef}, {@code struct}, {@code union},
 * {@code enum}, function definitions, variable declarations with dynamic array dimensions and
 * bitfields, {@code if}, {@code switch}, {@code for}, {@code while}, {@code do-while} and the common
 * operators. Everything is parsed into {@link BtStmt} / {@link BtExpr} trees which are executed
 * afterwards by {@link BtRuntime}.</p>
 *
 * @author ptma
 */
final class BtParser {

    private final List<BtToken> tokens;
    private int pos;

    private final Map<String, BtStructDef> structs = new LinkedHashMap<>();
    private final Map<String, BtEnumDef> enums = new LinkedHashMap<>();
    private final Map<String, BtType> typedefs = new LinkedHashMap<>();
    private final Map<String, Long> constants = new LinkedHashMap<>();
    private final Map<String, BtFunctionDef> functions = new LinkedHashMap<>();

    BtParser(List<BtToken> tokens) {
        this.tokens = tokens;
    }

    /** Initial endianness as stated by the template before the first field is read, if any. */
    private Boolean initialLittleEndian;
    /** Set once a template variable (something that consumes bytes) has been parsed. */
    private boolean sawDeclaration;
    /**
     * Non zero while a function body is parsed. Declarations inside a function are always
     * {@code local}: they are variables of the function, not fields of the payload, so
     * {@code string s;} must not consume bytes.
     */
    private int functionDepth;

    /**
     * Endianness declared before the first template variable, or {@code null} when the template does
     * not state one and the caller supplied default should be used.
     */
    Boolean initialLittleEndian() {
        return initialLittleEndian;
    }

    /**
     * Records the endianness call that is executed before any byte is consumed. Later calls only
     * affect subsequent fields, which is exactly how 010 Editor evaluates a template line by line.
     */
    private void recordInitialEndian(boolean littleEndian) {
        if (initialLittleEndian == null) {
            initialLittleEndian = littleEndian;
        }
    }

    /** Parse the whole template. */
    BtStmt.Block parse() {
        BtStmt.Block block = new BtStmt.Block();
        while (!atEnd()) {
            block.statements.add(parseStatement(true));
        }
        return block;
    }

    Map<String, BtStructDef> structs() {
        return structs;
    }

    Map<String, BtEnumDef> enums() {
        return enums;
    }

    Map<String, Long> constants() {
        return constants;
    }

    Map<String, BtFunctionDef> functions() {
        return functions;
    }

    // ------------------------------------------------------------------
    // Statements
    // ------------------------------------------------------------------

    private BtStmt parseStatement(boolean global) {
        BtToken token = peek();
        if (token.isOp(";")) {
            next();
            return new BtStmt.Block();
        }
        if (token.isOp("{")) {
            next();
            BtStmt.Block block = new BtStmt.Block();
            while (!peek().isOp("}")) {
                if (atEnd()) {
                    throw BtParseException.at(token.line, "Unterminated block");
                }
                block.statements.add(parseStatement(global));
            }
            expectOp("}");
            return block;
        }
        if (token.kind == BtToken.Kind.IDENT) {
            switch (token.text) {
                case "if":
                    return parseIf();
                case "switch":
                    return parseSwitch();
                case "for":
                    return parseFor();
                case "while":
                    return parseWhile(false);
                case "do":
                    return parseWhile(true);
                case "break":
                    next();
                    expectOp(";");
                    return new BtStmt.Break();
                case "continue":
                    next();
                    expectOp(";");
                    return new BtStmt.Continue();
                case "return":
                    next();
                    BtExpr value = null;
                    if (!peek().isOp(";")) {
                        value = parseExpression();
                    }
                    expectOp(";");
                    return new BtStmt.Return(value);
                case "typedef":
                    next();
                    parseTypedef();
                    return new BtStmt.Block();
                case "struct":
                case "union": {
                    int save = pos;
                    BtStmt declaration = tryParseAggregateDeclaration();
                    if (declaration != null) {
                        return declaration;
                    }
                    pos = save;
                    throw BtParseException.at(token.line, "Cannot parse " + token.text + " declaration");
                }
                case "enum": {
                    BtStmt declaration = tryParseAggregateDeclaration();
                    if (declaration != null) {
                        return declaration;
                    }
                    throw BtParseException.at(token.line, "Cannot parse enum declaration");
                }
                case "local":
                case "unsigned":
                case "signed":
                case "const":
                case "static":
                case "volatile":
                case "register":
                case "external":
                case "hidden":
                case "readonly":
                    break;
                default:
                    break;
            }
            BtFunctionDef function = tryParseFunctionDefinition();
            if (function != null) {
                return new BtStmt.Block();
            }
            BtStmt declaration = tryParseAggregateDeclaration();
            if (declaration != null) {
                return declaration;
            }
        }

        // Plain expression statement
        BtExpr expression = parseExpression();
        expectOp(";");
        if (expression instanceof BtExpr.Call call) {
            recordEndianCall(call);
            return new BtStmt.ExprStmt(expression);
        }
        return new BtStmt.ExprStmt(expression);
    }

    /**
     * Track the endianness call that runs before the first template variable. Such a call defines the
     * payload endianness, later calls only switch the endianness of the following fields.
     */
    private void recordEndianCall(BtExpr.Call call) {
        if (sawDeclaration) {
            return;
        }
        String name = call.name();
        if ("LittleEndian".equals(name)) {
            recordInitialEndian(true);
        } else if ("BigEndian".equals(name)) {
            recordInitialEndian(false);
        }
    }

    private BtStmt parseIf() {
        expectIdent("if");
        expectOp("(");
        BtExpr condition = parseExpression();
        expectOp(")");
        BtStmt thenBranch = parseStatement(false);
        BtStmt elseBranch = null;
        if (peek().isIdent("else")) {
            next();
            elseBranch = parseStatement(false);
        }
        return new BtStmt.If(condition, thenBranch, elseBranch);
    }

    private BtStmt parseSwitch() {
        expectIdent("switch");
        expectOp("(");
        BtExpr selector = parseExpression();
        expectOp(")");
        expectOp("{");
        List<BtStmt.Switch.Case> cases = new ArrayList<>();
        BtStmt.Switch.Case current = null;
        while (!peek().isOp("}")) {
            if (atEnd()) {
                throw BtParseException.at(peek().line, "Unterminated switch statement");
            }
            if (peek().isIdent("case")) {
                next();
                BtExpr label = parseExpression();
                expectOp(":");
                current = new BtStmt.Switch.Case(label);
                cases.add(current);
                continue;
            }
            if (peek().isIdent("default")) {
                next();
                expectOp(":");
                current = new BtStmt.Switch.Case(null);
                cases.add(current);
                continue;
            }
            if (current == null) {
                throw BtParseException.at(peek().line, "Statement outside of a case label in switch");
            }
            current.statements.add(parseStatement(false));
        }
        expectOp("}");
        return new BtStmt.Switch(selector, cases);
    }

    private BtStmt parseFor() {
        expectIdent("for");
        expectOp("(");
        BtExpr init = null;
        BtExpr condition = null;
        BtExpr update = null;
        if (!peek().isOp(";")) {
            init = parseSimpleExpression();
        }
        expectOp(";");
        if (!peek().isOp(";")) {
            condition = parseExpression();
        }
        expectOp(";");
        if (!peek().isOp(")")) {
            update = parseSimpleExpression();
        }
        expectOp(")");
        BtStmt body = parseStatement(false);
        return new BtStmt.For(init, condition, update, body);
    }

    private BtStmt parseWhile(boolean doWhile) {
        if (doWhile) {
            expectIdent("do");
        } else {
            expectIdent("while");
        }
        BtExpr condition;
        BtStmt body;
        if (doWhile) {
            body = parseStatement(false);
            expectIdent("while");
            expectOp("(");
            condition = parseExpression();
            expectOp(")");
            expectOp(";");
        } else {
            expectOp("(");
            condition = parseExpression();
            expectOp(")");
            body = parseStatement(false);
        }
        return new BtStmt.While(condition, body, doWhile);
    }

    // ------------------------------------------------------------------
    // Declarations
    // ------------------------------------------------------------------

    private void parseTypedef() {
        BtType type = parseTypeSpecifier(true);
        // typedef char myString[15];
        List<BtToken> nameTokens = new ArrayList<>();
        while (!peek().isOp(";") && !peek().isOp("<") && !atEnd()) {
            nameTokens.add(next());
        }
        // A typedef carries attributes too, most often the reader used to display its fields:
        // typedef struct { uint16 value; } DIVIDE_BY_100_SCALED <read=DivideBy100>;
        BtAttributes attributes = peek().isOp("<") ? parseAttributes() : BtAttributes.EMPTY;
        expectOp(";");
        if (nameTokens.isEmpty()) {
            return;
        }
        String name = nameTokens.get(0).text;
        BtType declared = type;
        if (nameTokens.size() > 1 && nameTokens.get(1).isOp("[")) {
            List<Long> dims = parseConstantDimensions(nameTokens, 1);
            declared = type.withFixedDims(dims);
        }
        if (attributes.readFunction() != null) {
            declared = declared.withReadFunction(attributes.readFunction());
        }
        typedefs.put(name, declared);
        if (type.structDef != null && type.structDef.name() != null && !type.structDef.name().isEmpty()) {
            structs.putIfAbsent(type.structDef.name(), type.structDef);
        }
    }

    private List<Long> parseConstantDimensions(List<BtToken> nameTokens, int from) {
        List<Long> dims = new ArrayList<>();
        int i = from;
        while (i < nameTokens.size()) {
            if (nameTokens.get(i).isOp("[")) {
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < nameTokens.size() && !nameTokens.get(i).isOp("]")) {
                    sb.append(nameTokens.get(i).text);
                    i++;
                }
                i++;
                dims.add(evaluateConstant(sb.toString()));
            } else {
                i++;
            }
        }
        return dims;
    }

    /**
     * Parse a {@code <...>} attribute list. Values are kept as plain text, while values written as
     * {@code (<expression>)} are compiled so they can be evaluated per declaration.
     */
    private BtAttributes parseAttributes() {
        BtAttributes attributes = new BtAttributes();
        expectOp("<");
        while (!peek().isOp(">")) {
            if (atEnd()) {
                throw BtParseException.at(peek().line, "Unterminated attribute list");
            }
            if (peek().isOp(",")) {
                next();
                continue;
            }
            if (peek().kind != BtToken.Kind.IDENT) {
                next();
                continue;
            }
            String key = next().text;
            if (!peek().isOp("=")) {
                // Bare flag such as <hidden>, treated as hidden=true
                attributes.put(key, "true");
                continue;
            }
            next(); // '='
            if (peek().isOp("(")) {
                int before = pos;
                next();
                BtExpr expression = parseExpression();
                expectOp(")");
                attributes.putExpression(key, expression);
                if (before == pos) {
                    continue;
                }
                continue;
            }
            attributes.put(key, readAttributeValue());
        }
        expectOp(">");
        return attributes;
    }

    /**
     * Read a single attribute value: a quoted string, a function name or a bare token sequence up to
     * the next comma or the closing bracket.
     */
    private String readAttributeValue() {
        BtToken token = peek();
        if (token.kind == BtToken.Kind.STRING || token.kind == BtToken.Kind.CHAR) {
            next();
            return '"' + token.text + '"';
        }
        if (token.isOp("(")) {
            // Parenthesised expression kept as text, e.g. <fgcolor=(0xFF0000)>
            int start = pos;
            skipBalanced("(", ")");
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < pos; i++) {
                sb.append(tokens.get(i).text);
            }
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        while (!atEnd()) {
            BtToken current = peek();
            if (depth == 0 && (current.isOp(",") || current.isOp(">"))) {
                break;
            }
            if (current.isOp("(")) {
                depth++;
            } else if (current.isOp(")")) {
                if (depth == 0) {
                    break;
                }
                depth--;
            }
            sb.append(next().text);
        }
        return sb.toString();
    }

    private long evaluateConstant(String text) {
        try {
            List<BtToken> exprTokens = new ArrayList<>();
            for (BtToken t : new BtLexer(text, "<constant>").tokenize()) {
                if (t.kind != BtToken.Kind.EOF) {
                    exprTokens.add(t);
                }
            }
            BtParser sub = new BtParser(exprTokens);
            BtExpr expr = sub.parseExpression();
            Object value = expr.eval(new BtRuntime(new byte[0], true, structs, enums));
            return BtExpr.asLong(value);
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /**
     * Try to parse a declaration such as {@code struct FOO f;} or {@code int a[4];}. Returns
     * {@code null} when the tokens do not start a declaration so the caller can retry as an
     * expression statement.
     */
    private BtStmt tryParseAggregateDeclaration() {
        int save = pos;
        try {
            // Inside a function every declaration is a local variable: it must not read from the
            // payload, otherwise `string s;` in a helper would consume bytes of the record.
            return parseDeclaration(functionDepth > 0);
        } catch (RuntimeException e) {
            pos = save;
            return null;
        }
    }

    /**
     * Try to parse a function definition such as {@code string DivideBy100( uint16 raw ) { ... }}.
     * <p>The tokens are rewound and {@code null} is returned when they turn out to be an ordinary
     * declaration, so {@code int a[4];} and {@code struct FOO f;} keep working. The body itself is
     * parsed outside of the recovery block: a syntax error inside a real function must be reported
     * instead of being swallowed as "not a function".</p>
     */
    private BtFunctionDef tryParseFunctionDefinition() {
        int save = pos;
        BtType returnType;
        String name;
        List<BtFunctionDef.Param> params = new ArrayList<>();
        try {
            returnType = parseTypeSpecifier(false);
            if (peek().kind != BtToken.Kind.IDENT) {
                pos = save;
                return null;
            }
            name = next().text;
            if (!peek().isOp("(")) {
                pos = save;
                return null;
            }
            next();
            while (!peek().isOp(")")) {
                if (atEnd() || peek().isOp(";") || peek().isOp("{")) {
                    pos = save;
                    return null;
                }
                // `void F( void )` declares no parameters at all
                if (peek().isIdent("void") && peek(1).isOp(")")) {
                    next();
                    break;
                }
                params.add(parseFunctionParameter());
                if (peek().isOp(",")) {
                    next();
                }
            }
            expectOp(")");
            if (!peek().isOp("{")) {
                // Declaration that only looks like a function, e.g. `int f(5);`
                pos = save;
                return null;
            }
        } catch (RuntimeException e) {
            pos = save;
            return null;
        }

        functionDepth++;
        BtStmt.Block body;
        try {
            body = parseFunctionBody();
        } finally {
            functionDepth--;
        }
        BtFunctionDef definition = new BtFunctionDef(name, returnType, params, body);
        functions.put(name, definition);
        return definition;
    }

    private BtFunctionDef.Param parseFunctionParameter() {
        BtType type = parseTypeSpecifier(false);
        while (peek().kind == BtToken.Kind.IDENT
            && (peek().text.equals("const") || peek().text.equals("const_ref"))) {
            next();
        }
        if (peek().isOp("&") || peek().isOp("*")) {
            // Reference / pointer parameter, passed by value here
            next();
        }
        String name = null;
        if (peek().kind == BtToken.Kind.IDENT) {
            name = next().text;
        }
        // Array parameters such as `uchar data[]` are passed as the whole array value
        while (peek().isOp("[")) {
            skipBalanced("[", "]");
        }
        return new BtFunctionDef.Param(name, type);
    }

    private BtStmt.Block parseFunctionBody() {
        int line = peek().line;
        expectOp("{");
        BtStmt.Block block = new BtStmt.Block();
        while (!peek().isOp("}")) {
            if (atEnd()) {
                throw BtParseException.at(line, "Unterminated function body");
            }
            block.statements.add(parseStatement(true));
        }
        expectOp("}");
        return block;
    }

    private BtStmt parseDeclaration(boolean localContext) {
        boolean local = localContext;
        boolean moreModifiers = true;
        while (moreModifiers) {
            moreModifiers = false;
            BtToken token = peek();
            if (token.kind == BtToken.Kind.IDENT) {
                if (token.text.equals("local")) {
                    next();
                    local = true;
                    moreModifiers = true;
                }
            }
        }

        BtType type = parseTypeSpecifier(false);
        // Skip storage / qualifier keywords that follow the type
        while (peek().kind == BtToken.Kind.IDENT
            && (peek().text.equals("const") || peek().text.equals("static")
            || peek().text.equals("volatile") || peek().text.equals("external")
            || peek().text.equals("hidden") || peek().text.equals("readonly"))) {
            next();
        }

        List<BtStmt> declarations = new ArrayList<>();
        BtStmt.Block statement = new BtStmt.Block();
        while (true) {
            String name = null;
            List<BtExpr> arraySizes = new ArrayList<>();
            List<BtExpr> structArgs = new ArrayList<>();
            BtExpr bitWidth = null;
            BtExpr initializer = null;
            int line = peek().line;

            if (peek().kind == BtToken.Kind.IDENT) {
                name = next().text;
            } else if (peek().isOp("(")) {
                // Function pointer style declaration, unsupported but tolerated
                skipBalanced("(", ")");
                if (peek().kind == BtToken.Kind.IDENT) {
                    name = next().text;
                }
            }

            // Struct arguments: VarSizeStruct s(5);
            if (peek().isOp("(") && type.isStruct()) {
                next();
                while (!peek().isOp(")")) {
                    structArgs.add(parseAssignment());
                    if (peek().isOp(",")) {
                        next();
                    }
                }
                expectOp(")");
            }

            // Bitfield: int a : 3;
            if (peek().isOp(":")) {
                next();
                bitWidth = parseAssignment();
            }

            while (peek().isOp("[")) {
                next();
                arraySizes.add(parseExpression());
                expectOp("]");
            }

            // Attributes: <name="version", format=hex, comment="...">
            BtAttributes attributes = BtAttributes.EMPTY;
            if (peek().isOp("<")) {
                attributes = parseAttributes();
            }

            if (peek().isOp("=")) {
                next();
                initializer = parseAssignment();
            }

            if (name != null) {
                statement.statements.add(new BtStmt.Declaration(type, name, local, false,
                    arraySizes, structArgs, bitWidth, initializer, line, attributes));
                if (!local) {
                    // A template variable consumes bytes, later endian calls are plain switches
                    sawDeclaration = true;
                }
            }

            if (peek().isOp(",")) {
                next();
                continue;
            }
            break;
        }
        expectOp(";");
        return statement;
    }

    private BtType parseTypeSpecifier(boolean allowAnonymousName) {
        boolean unsigned = false;
        boolean signed = false;
        while (peek().kind == BtToken.Kind.IDENT
            && (peek().text.equals("unsigned") || peek().text.equals("signed") || peek().text.equals("const")
            || peek().text.equals("static") || peek().text.equals("volatile") || peek().text.equals("register"))) {
            String modifier = next().text;
            if (modifier.equals("unsigned")) {
                unsigned = true;
            } else if (modifier.equals("signed")) {
                signed = true;
            }
        }

        BtToken token = peek();
        if (token.kind == BtToken.Kind.IDENT) {
            if (token.text.equals("struct") || token.text.equals("union")) {
                boolean isUnion = token.text.equals("union");
                next();
                String name = null;
                if (peek().kind == BtToken.Kind.IDENT) {
                    name = next().text;
                }
                List<String> params = new ArrayList<>();
                if (peek().isOp("(")) {
                    next();
                    while (!peek().isOp(")")) {
                        if (peek().kind == BtToken.Kind.IDENT) {
                            params.add(next().text);
                        } else {
                            next();
                        }
                        if (peek().isOp(",")) {
                            next();
                        }
                    }
                    expectOp(")");
                }
                if (peek().isOp("{")) {
                    BtStructDef definition = parseStructBody(name, params, isUnion);
                    if (name != null) {
                        structs.put(name, definition);
                    }
                    return BtType.ofStruct(definition);
                }
                if (name != null && structs.containsKey(name)) {
                    return BtType.ofStruct(structs.get(name));
                }
                if (name == null) {
                    throw BtParseException.at(token.line, "Anonymous struct without a body");
                }
                // Forward declaration: register a placeholder that will be filled later
                BtStructDef forward = new BtStructDef(name, params, new BtStmt.Block(), isUnion);
                structs.putIfAbsent(name, forward);
                return BtType.ofStruct(forward);
            }
            if (token.text.equals("enum")) {
                next();
                String name = null;
                if (peek().kind == BtToken.Kind.IDENT) {
                    name = next().text;
                }
                BtType baseType = BtType.int32();
                if (peek().isOp("<")) {
                    next();
                    baseType = parseTypeSpecifier(false).withoutEnum();
                    expectOp(">");
                }
                if (peek().isOp("{")) {
                    BtEnumDef definition = parseEnumBody(name, baseType);
                    if (name != null) {
                        enums.put(name, definition);
                    }
                    return BtType.ofEnum(definition, baseType);
                }
                if (name != null && enums.containsKey(name)) {
                    return BtType.ofEnum(enums.get(name), enums.get(name).baseType);
                }
                BtEnumDef forward = new BtEnumDef(name == null ? "" : name, baseType);
                if (name != null) {
                    enums.putIfAbsent(name, forward);
                }
                return BtType.ofEnum(forward, baseType);
            }
            BtType builtin = BtType.builtin(token.text);
            if (builtin != null) {
                next();
                // Only an explicit modifier changes the signedness, "ushort" keeps its own
                if (unsigned) {
                    return builtin.withSign(false);
                }
                if (signed) {
                    return builtin.withSign(true);
                }
                return builtin;
            }
            if (typedefs.containsKey(token.text)) {
                next();
                return typedefs.get(token.text);
            }
            if (allowAnonymousName) {
                // A typedef of an unknown type: keep the name so the caller can report it
                return null;
            }
        }
        throw BtParseException.at(token.line, "Unknown type '" + token + "'");
    }

    private BtStructDef parseStructBody(String name, List<String> params, boolean isUnion) {
        expectOp("{");
        BtStmt.Block body = new BtStmt.Block();
        while (!peek().isOp("}")) {
            if (atEnd()) {
                throw BtParseException.at(peek().line, "Unterminated struct body");
            }
            body.statements.add(parseStatement(false));
        }
        expectOp("}");
        return new BtStructDef(name == null ? "" : name, params, body, isUnion);
    }

    private BtEnumDef parseEnumBody(String name, BtType baseType) {
        expectOp("{");
        BtEnumDef definition = new BtEnumDef(name == null ? "" : name, baseType);
        long implicitValue = 0;
        while (!peek().isOp("}")) {
            if (atEnd()) {
                throw BtParseException.at(peek().line, "Unterminated enum body");
            }
            if (peek().kind != BtToken.Kind.IDENT) {
                throw BtParseException.at(peek().line, "Expected an enum constant");
            }
            String constantName = next().text;
            long value;
            if (peek().isOp("=")) {
                next();
                value = evaluateConstantTokensUntilComma();
            } else {
                value = implicitValue;
            }
            definition.constants.put(constantName, value);
            constants.put(constantName, value);
            implicitValue = value + 1;
            if (peek().isOp(",")) {
                next();
            }
        }
        expectOp("}");
        return definition;
    }

    private long evaluateConstantTokensUntilComma() {
        List<BtToken> exprTokens = new ArrayList<>();
        int depth = 0;
        while (!atEnd()) {
            BtToken t = peek();
            if (depth == 0 && (t.isOp(",") || t.isOp("}"))) {
                break;
            }
            if (t.isOp("(")) {
                depth++;
            } else if (t.isOp(")")) {
                depth--;
            }
            exprTokens.add(next());
        }
        BtParser sub = new BtParser(exprTokens);
        BtExpr expr = sub.parseExpression();
        BtRuntime stub = new BtRuntime(new byte[0], true, structs, enums);
        stub.registerConstants(constants);
        return BtExpr.asLong(expr.eval(stub));
    }

    private void skipBalanced(String open, String close) {
        expectOp(open);
        int depth = 1;
        while (!atEnd() && depth > 0) {
            BtToken t = next();
            if (t.isOp(open)) {
                depth++;
            } else if (t.isOp(close)) {
                depth--;
            }
        }
    }

    // ------------------------------------------------------------------
    // Expressions
    // ------------------------------------------------------------------

    BtExpr parseExpression() {
        return parseAssignment();
    }

    private BtExpr parseAssignment() {
        BtExpr left = parseConditional();
        BtToken token = peek();
        if (token.kind == BtToken.Kind.OP) {
            switch (token.text) {
                case "=":
                case "+=":
                case "-=":
                case "*=":
                case "/=":
                case "%=":
                case "&=":
                case "|=":
                case "^=": {
                    next();
                    BtExpr right = parseAssignment();
                    return new BtExpr.Assign(left, token.text, right, token.line);
                }
                default:
                    break;
            }
        }
        return left;
    }

    private BtExpr parseConditional() {
        BtExpr condition = parseBinary(0);
        if (peek().isOp("?")) {
            int line = next().line;
            BtExpr whenTrue = parseAssignment();
            expectOp(":");
            BtExpr whenFalse = parseConditional();
            return new BtExpr.Conditional(condition, whenTrue, whenFalse);
        }
        return condition;
    }

    private static final String[][] BINARY_LEVELS = {
        {"||"},
        {"&&"},
        {"|"},
        {"^"},
        {"&"},
        {"==", "!="},
        {"<", ">", "<=", ">="},
        {"<<", ">>"},
        {"+", "-"},
        {"*", "/", "%"}
    };

    private BtExpr parseBinary(int level) {
        if (level >= BINARY_LEVELS.length) {
            return parseUnary();
        }
        BtExpr left = parseBinary(level + 1);
        while (true) {
            BtToken token = peek();
            if (token.kind != BtToken.Kind.OP) {
                return left;
            }
            boolean matched = false;
            for (String op : BINARY_LEVELS[level]) {
                if (token.text.equals(op)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return left;
            }
            next();
            BtExpr right = parseBinary(level + 1);
            left = new BtExpr.Binary(token.text, left, right, token.line);
        }
    }

    private BtExpr parseUnary() {
        BtToken token = peek();
        if (token.kind == BtToken.Kind.OP) {
            switch (token.text) {
                case "!":
                case "~":
                case "-":
                case "+": {
                    next();
                    return new BtExpr.Unary(token.text, parseUnary());
                }
                case "++":
                case "--": {
                    next();
                    return new BtExpr.IncDec(parseUnary(), token.text, true, token.line);
                }
                case "&": {
                    // Address-of has no meaning for decoding, ignore the operator
                    next();
                    return parseUnary();
                }
                default:
                    break;
            }
        }
        // Cast expression: (int) expr or (MyStruct) expr
        if (token.isOp("(")) {
            int castType = tryParseCastType();
            if (castType >= 0) {
                // The look-ahead stops on the opening parenthesis, the type name follows it
                expectOp("(");
                BtType type = parseTypeSpecifier(false);
                expectOp(")");
                return new BtExpr.Cast(type, parseUnary());
            }
        }
        return parsePostfix();
    }

    /**
     * Look ahead to decide whether the parenthesised tokens form a type name. Returns the token
     * index of the closing parenthesis, or {@code -1} when this is not a cast.
     */
    private int tryParseCastType() {
        int i = pos;
        if (!tokens.get(i).isOp("(")) {
            return -1;
        }
        i++;
        boolean sawTypeKeyword = false;
        while (i < tokens.size() && !tokens.get(i).isOp(")")) {
            BtToken t = tokens.get(i);
            if (t.kind != BtToken.Kind.IDENT) {
                return -1;
            }
            if (BtType.builtin(t.text) != null || typedefs.containsKey(t.text)
                || t.text.equals("struct") || t.text.equals("union") || t.text.equals("enum")
                || t.text.equals("unsigned") || t.text.equals("signed") || t.text.equals("const")) {
                sawTypeKeyword = true;
            }
            i++;
        }
        if (i >= tokens.size() || !tokens.get(i).isOp(")")) {
            return -1;
        }
        return sawTypeKeyword ? i : -1;
    }

    private BtExpr parsePostfix() {
        BtExpr expression = parsePrimary();
        while (true) {
            BtToken token = peek();
            if (token.isOp("[")) {
                next();
                BtExpr index = parseExpression();
                expectOp("]");
                expression = new BtExpr.Index(expression, index);
            } else if (token.isOp(".")) {
                next();
                String member = expectIdentifier();
                expression = new BtExpr.Member(expression, member);
            } else if (token.isOp("(")) {
                next();
                List<BtExpr> args = new ArrayList<>();
                while (!peek().isOp(")")) {
                    args.add(parseAssignment());
                    if (peek().isOp(",")) {
                        next();
                    }
                }
                expectOp(")");
                expression = new BtExpr.Call(nameOf(expression, token.line), args, token.line);
            } else if (token.isOp("++") || token.isOp("--")) {
                next();
                expression = new BtExpr.IncDec(expression, token.text, false, token.line);
            } else {
                return expression;
            }
        }
    }

    private String nameOf(BtExpr expression, int line) {
        if (expression instanceof BtExpr.Ident) {
            return ((BtExpr.Ident) expression).name;
        }
        throw BtParseException.at(line, "Invalid function call target");
    }

    private BtExpr parsePrimary() {
        BtToken token = peek();
        switch (token.kind) {
            case NUMBER: {
                next();
                return new BtExpr.Literal(parseNumber(token.text, token.line));
            }
            case STRING: {
                next();
                StringBuilder sb = new StringBuilder(token.text);
                while (peek().kind == BtToken.Kind.STRING) {
                    sb.append(next().text);
                }
                return new BtExpr.Literal(sb.toString());
            }
            case CHAR: {
                next();
                return new BtExpr.Literal((long) (token.text.isEmpty() ? 0 : token.text.charAt(0)));
            }
            case IDENT: {
                if (token.text.equals("true")) {
                    next();
                    return new BtExpr.Literal(1L);
                }
                if (token.text.equals("false")) {
                    next();
                    return new BtExpr.Literal(0L);
                }
                if (token.text.equals("null") || token.text.equals("NULL")) {
                    next();
                    return new BtExpr.Literal(null);
                }
                next();
                return new BtExpr.Ident(token.text, token.line);
            }
            case OP: {
                if (token.isOp("(")) {
                    next();
                    BtExpr expression = parseExpression();
                    expectOp(")");
                    return expression;
                }
                break;
            }
            default:
                break;
        }
        throw BtParseException.at(token.line, "Unexpected token '" + token + "' in expression");
    }

    /** Parse a comma separated expression list, used by {@code for} init/update clauses. */
    private BtExpr parseSimpleExpression() {
        BtExpr first = parseAssignment();
        while (peek().isOp(",")) {
            next();
            parseAssignment();
        }
        return first;
    }

    static Object parseNumber(String text, int line) {
        String value = text;
        // Hexadecimal and binary literals may only carry an integer suffix. In {@code 0x1F} the
        // trailing "F" is a digit, not a float marker: stripping it would silently turn the literal
        // into 0x1 and break any enum constant declared with a value ending in 0xF.
        if (value.startsWith("0x") || value.startsWith("0X")) {
            return parseHex(dropIntegerSuffix(value.substring(2)));
        }
        if (value.startsWith("0b") || value.startsWith("0B")) {
            String bits = dropIntegerSuffix(value.substring(2));
            return Long.parseUnsignedLong(bits.isEmpty() ? "0" : bits, 2);
        }
        boolean floating = value.indexOf('.') >= 0 || value.indexOf('e') >= 0 || value.indexOf('E') >= 0;
        String digits = dropSuffix(value);
        if (floating) {
            return Double.parseDouble(digits);
        }
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            try {
                return Long.parseUnsignedLong(digits);
            } catch (NumberFormatException ex) {
                throw BtParseException.at(line, "Invalid number '" + text + "'");
            }
        }
    }

    private static long parseHex(String digits) {
        if (digits.isEmpty()) {
            return 0L;
        }
        java.math.BigInteger big = new java.math.BigInteger(digits, 16);
        return big.longValue();
    }

    /**
     * Strip the suffix of a decimal or floating literal: {@code u}, {@code l}, {@code f} and the
     * 010 Editor {@code i} size marker.
     */
    private static String dropSuffix(String text) {
        int end = text.length();
        while (end > 0) {
            char c = Character.toLowerCase(text.charAt(end - 1));
            if (c == 'u' || c == 'l' || c == 'f' || c == 'i') {
                end--;
            } else {
                break;
            }
        }
        return text.substring(0, end);
    }

    /**
     * Strip the suffix of a hexadecimal or binary literal. Only {@code u}/{@code l} qualify here,
     * because {@code f} is a valid hex digit.
     */
    private static String dropIntegerSuffix(String text) {
        int end = text.length();
        while (end > 0) {
            char c = Character.toLowerCase(text.charAt(end - 1));
            if (c == 'u' || c == 'l') {
                end--;
            } else {
                break;
            }
        }
        return text.substring(0, end);
    }

    // ------------------------------------------------------------------
    // Token helpers
    // ------------------------------------------------------------------

    private BtToken peek() {
        return tokens.get(Math.min(pos, tokens.size() - 1));
    }

    /** Token {@code offset} positions ahead, clamped to the end of the token list. */
    private BtToken peek(int offset) {
        return tokens.get(Math.min(pos + offset, tokens.size() - 1));
    }

    private BtToken next() {
        BtToken token = peek();
        if (pos < tokens.size() - 1) {
            pos++;
        }
        return token;
    }

    private boolean atEnd() {
        return peek().kind == BtToken.Kind.EOF;
    }

    private void expectOp(String op) {
        BtToken token = peek();
        if (!token.isOp(op)) {
            throw BtParseException.at(token.line, "Expected '" + op + "' but found '" + token + "'");
        }
        next();
    }

    private void expectIdent(String ident) {
        BtToken token = peek();
        if (!token.isIdent(ident)) {
            throw BtParseException.at(token.line, "Expected '" + ident + "' but found '" + token + "'");
        }
        next();
    }

    private String expectIdentifier() {
        BtToken token = peek();
        if (token.kind != BtToken.Kind.IDENT) {
            throw BtParseException.at(token.line, "Expected an identifier but found '" + token + "'");
        }
        next();
        return token.text;
    }
}
