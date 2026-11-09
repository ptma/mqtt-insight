package com.mqttinsight.codec.bt;

import java.util.ArrayList;
import java.util.List;

/**
 * Statement node of a binary template.
 *
 * @author ptma
 */
abstract class BtStmt {

    abstract void exec(BtRuntime rt);

    static final class Block extends BtStmt {

        final List<BtStmt> statements = new ArrayList<>();

        @Override
        void exec(BtRuntime rt) {
            for (BtStmt statement : statements) {
                statement.exec(rt);
            }
        }
    }

    static final class ExprStmt extends BtStmt {

        private final BtExpr expression;

        ExprStmt(BtExpr expression) {
            this.expression = expression;
        }

        @Override
        void exec(BtRuntime rt) {
            expression.eval(rt);
        }
    }

    /**
     * Declares a template variable. Every declaration consumes bytes from the input unless it is
     * marked {@code local}.
     */
    static final class Declaration extends BtStmt {

        final BtType type;
        /** Name used inside expressions. */
        final String name;
        final boolean local;
        final boolean readOnlyValue;
        final List<BtExpr> arraySizes;
        final List<BtExpr> structArgs;
        /** Bit width for bitfield declarations, {@code null} when not a bitfield. */
        final BtExpr bitWidth;
        /** Initializer of a {@code local} variable, {@code null} when absent. */
        final BtExpr initializer;
        final int line;
        /** {@code <...>} attributes such as {@code name}, {@code format} or {@code pos}. */
        final BtAttributes attributes;

        Declaration(BtType type, String name, boolean local, boolean readOnlyValue,
                    List<BtExpr> arraySizes, List<BtExpr> structArgs, BtExpr bitWidth,
                    BtExpr initializer, int line, BtAttributes attributes) {
            this.type = type;
            this.name = name;
            this.local = local;
            this.readOnlyValue = readOnlyValue;
            this.arraySizes = arraySizes;
            this.structArgs = structArgs;
            this.bitWidth = bitWidth;
            this.initializer = initializer;
            this.line = line;
            this.attributes = attributes == null ? BtAttributes.EMPTY : attributes;
        }

        /** Field name used in the result tree, which may differ from {@link #name} via {@code name="..."}. */
        String outputName() {
            String alias = attributes.alias();
            return alias != null ? alias : name;
        }

        @Override
        void exec(BtRuntime rt) {
            rt.declare(this);
        }
    }

    static final class If extends BtStmt {

        private final BtExpr condition;
        private final BtStmt thenBranch;
        private final BtStmt elseBranch;

        If(BtExpr condition, BtStmt thenBranch, BtStmt elseBranch) {
            this.condition = condition;
            this.thenBranch = thenBranch;
            this.elseBranch = elseBranch;
        }

        @Override
        void exec(BtRuntime rt) {
            if (BtExpr.truthy(condition.eval(rt))) {
                if (thenBranch != null) {
                    thenBranch.exec(rt);
                }
            } else if (elseBranch != null) {
                elseBranch.exec(rt);
            }
        }
    }

    static final class Switch extends BtStmt {

        static final class Case {

            /** {@code null} for the {@code default} label. */
            final BtExpr label;
            final List<BtStmt> statements = new ArrayList<>();

            Case(BtExpr label) {
                this.label = label;
            }
        }

        private final BtExpr selector;
        private final List<Case> cases;

        Switch(BtExpr selector, List<Case> cases) {
            this.selector = selector;
            this.cases = cases;
        }

        @Override
        void exec(BtRuntime rt) {
            // Case labels are read through the type of the selector, so `switch (tag)` with a signed
            // byte matches `case 0xC6` even though the byte itself reads back as -58. A signed case
            // label makes the comparison signed as well.
            BtType selectorType = selector.declaredType(rt);
            if (selectorType != null && !selectorType.isInteger()) {
                selectorType = null;
            }
            long selectorValue = selector.evalLong(rt);
            int start = -1;
            int defaultIndex = -1;
            for (int i = 0; i < cases.size(); i++) {
                Case c = cases.get(i);
                if (c.label == null) {
                    defaultIndex = i;
                } else {
                    BtType labelType = c.label.declaredType(rt);
                    BtType compareType = BtType.comparisonType(selectorType,
                        labelType != null && labelType.isInteger() ? labelType : null);
                    long value = selectorValue;
                    long label = c.label.evalLong(rt);
                    if (compareType != null) {
                        value = compareType.coerce(value);
                        label = compareType.coerce(label);
                    }
                    if (label == value) {
                        start = i;
                        break;
                    }
                }
            }
            if (start < 0) {
                start = defaultIndex;
            }
            if (start < 0) {
                return;
            }
            // C semantics: fall through until a break is executed
            for (int i = start; i < cases.size(); i++) {
                for (BtStmt statement : cases.get(i).statements) {
                    try {
                        statement.exec(rt);
                    } catch (BtRuntime.BreakSignal signal) {
                        return;
                    }
                }
            }
        }
    }

    static final class For extends BtStmt {

        private final BtExpr init;
        private final BtExpr condition;
        private final BtExpr update;
        private final BtStmt body;

        For(BtExpr init, BtExpr condition, BtExpr update, BtStmt body) {
            this.init = init;
            this.condition = condition;
            this.update = update;
            this.body = body;
        }

        @Override
        void exec(BtRuntime rt) {
            if (init != null) {
                init.eval(rt);
            }
            while (condition == null || BtExpr.truthy(condition.eval(rt))) {
                rt.loopGuard();
                try {
                    body.exec(rt);
                } catch (BtRuntime.BreakSignal signal) {
                    return;
                } catch (BtRuntime.ContinueSignal signal) {
                    // fall through to update
                }
                if (update != null) {
                    update.eval(rt);
                }
            }
        }
    }

    static final class While extends BtStmt {

        private final BtExpr condition;
        private final BtStmt body;
        private final boolean doWhile;

        While(BtExpr condition, BtStmt body, boolean doWhile) {
            this.condition = condition;
            this.body = body;
            this.doWhile = doWhile;
        }

        @Override
        void exec(BtRuntime rt) {
            if (doWhile) {
                do {
                    rt.loopGuard();
                    try {
                        body.exec(rt);
                    } catch (BtRuntime.BreakSignal signal) {
                        return;
                    } catch (BtRuntime.ContinueSignal signal) {
                        // evaluate condition
                    }
                } while (BtExpr.truthy(condition.eval(rt)));
                return;
            }
            while (BtExpr.truthy(condition.eval(rt))) {
                rt.loopGuard();
                try {
                    body.exec(rt);
                } catch (BtRuntime.BreakSignal signal) {
                    return;
                } catch (BtRuntime.ContinueSignal signal) {
                    // next iteration
                }
            }
        }
    }

    static final class Break extends BtStmt {

        @Override
        void exec(BtRuntime rt) {
            throw new BtRuntime.BreakSignal();
        }
    }

    static final class Continue extends BtStmt {

        @Override
        void exec(BtRuntime rt) {
            throw new BtRuntime.ContinueSignal();
        }
    }

    static final class Return extends BtStmt {

        private final BtExpr value;

        Return(BtExpr value) {
            this.value = value;
        }

        @Override
        void exec(BtRuntime rt) {
            throw new BtRuntime.ReturnSignal(value == null ? null : value.eval(rt));
        }
    }
}
