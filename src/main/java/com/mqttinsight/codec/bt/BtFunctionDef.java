package com.mqttinsight.codec.bt;

import java.util.List;

/**
 * A function declared by a template, for example the formatter used by a {@code read} attribute:
 * <pre>{@code
 * string DivideBy100( uint16 raw ) {
 *     string s;
 *     SPrintf( s, "%lg", raw / 100.0 );
 *     return s;
 * }
 * uint16 tempValue <read=DivideBy100>;
 * }</pre>
 * <p>Functions are executed by {@link BtRuntime} when the template calls them or when a variable
 * asks for them through {@code <read=...>}.</p>
 *
 * @author ptma
 */
final class BtFunctionDef {

    /**
     * One parameter. The type is kept so an omitted argument can be given the default value of its
     * declared type instead of {@code null}.
     */
    record Param(String name, BtType type) {
    }

    final String name;
    final BtType returnType;
    final List<Param> params;
    final BtStmt.Block body;

    BtFunctionDef(String name, BtType returnType, List<Param> params, BtStmt.Block body) {
        this.name = name;
        this.returnType = returnType;
        this.params = params;
        this.body = body;
    }

    @Override
    public String toString() {
        return name + "(" + params.size() + ")";
    }
}
