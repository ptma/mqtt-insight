package com.mqttinsight.codec.bt;

import java.util.ArrayList;
import java.util.List;

/**
 * Definition of a {@code struct} or {@code union} declared in a template.
 *
 * @author ptma
 */
final class BtStructDef {

    private final String name;
    private final List<String> params;
    private final BtStmt.Block body;
    private final boolean union;

    BtStructDef(String name, List<String> params, BtStmt.Block body, boolean union) {
        this.name = name;
        this.params = params == null ? new ArrayList<>() : params;
        this.body = body;
        this.union = union;
    }

    String name() {
        return name;
    }

    List<String> params() {
        return params;
    }

    BtStmt.Block body() {
        return body;
    }

    boolean isUnion() {
        return union;
    }

    @Override
    public String toString() {
        return (union ? "union " : "struct ") + name;
    }
}
