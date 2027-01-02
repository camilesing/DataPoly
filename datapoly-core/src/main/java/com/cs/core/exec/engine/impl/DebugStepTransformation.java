// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.engine.impl;

import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.classgen.GeneratorContext;
import org.codehaus.groovy.ast.CodeVisitorSupport;
import org.codehaus.groovy.ast.ConstructorNode;
import org.codehaus.groovy.ast.ModuleNode;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.TupleExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.CaseStatement;
import org.codehaus.groovy.ast.stmt.CatchStatement;
import org.codehaus.groovy.ast.stmt.DoWhileStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.ast.stmt.ForStatement;
import org.codehaus.groovy.ast.stmt.IfStatement;
import org.codehaus.groovy.ast.stmt.SwitchStatement;
import org.codehaus.groovy.ast.stmt.SynchronizedStatement;
import org.codehaus.groovy.ast.stmt.TryCatchStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.ast.stmt.WhileStatement;
import org.codehaus.groovy.control.CompilePhase;
import org.codehaus.groovy.control.customizers.CompilationCustomizer;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.SourceUnit;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The debug compilation (B1): a CONVERSION customizer that puts {@code __dp.step(line)} in front of every
 * statement of the script — the script body, every method and constructor the script declares, every class it
 * declares, and the body of every closure wherever it is written (a closure's code is a block of its own). The
 * line is the statement's {@code getLineNumber()}, so the trace the debug panel shows is the line the script
 * author reads. A statement nested without a block of its own ({@code if (x) return 1}, a one-line loop body)
 * is wrapped into one through its parent's setter: the step needs a place before the statement.
 *
 * <p>Runs after {@code AnnotationGuard} and before the sandbox's semantic checks: the guard has already refused
 * the annotations whose transforms run code while compiling, and the expression checker that runs at the end
 * of the semantic analysis sees the injected calls — a call on a receiver of the unknown type {@code __dp} with
 * the method name {@code step}, neither of which any rule refuses. The variable {@code __dp} is a binding
 * variable the executor puts in for a debug run only ({@link DebugHook}); a script compiled this way cannot run
 * without one, which is why the debug classes live in their own cache and the production compilation is untouched.
 *
 * <p>No {@code def} hoisting: a local declared with {@code def} stays a local of the script's {@code run()},
 * invisible to the hook. Variable snapshots are a later version's feature (decision ④).
 */
final class DebugStepTransformation extends CompilationCustomizer {

    /** The binding variable the injected calls go through; the executor binds a {@link DebugHook} under it. */
    static final String HOOK_VARIABLE = "__dp";
    /** The method the hook offers. */
    static final String STEP_METHOD = "step";

    DebugStepTransformation() {
        super(CompilePhase.CONVERSION);
    }

    @Override
    public void call(SourceUnit source, GeneratorContext context, ClassNode classNode) throws CompilationFailedException {
        ModuleNode module = source.getAST();
        // the customizer runs once per class of the module; the script body is walked on each call (idempotent:
        // a block that already carries its steps is left alone) and the members of the node at hand only.
        // Only the script class: the classes a script declares have no access to the script's binding, so a step
        // call in their methods would be a MissingProperty at run time (a script-declared class runs its own
        // code outside the trace, as a module call does)
        instrument(module.getStatementBlock());
        if (!classNode.isScript()) {
            return;
        }
        for (org.codehaus.groovy.ast.MethodNode method : classNode.getMethods()) {
            if (method.getDeclaringClass() == classNode && method.getCode() instanceof BlockStatement) {
                instrument((BlockStatement) method.getCode());
            }
        }
        if (classNode.getObjectInitializerStatements() instanceof BlockStatement) {
            instrument((BlockStatement) classNode.getObjectInitializerStatements());
        }
    }

    /** Every statement of the block gets its step in front, then its own nested statements are walked. */
    private static void instrument(BlockStatement block) {
        if (null == block || instrumented(block)) {
            return;
        }
        List<Statement> statements = new ArrayList<>(block.getStatements());
        block.getStatements().clear();
        for (Statement statement : statements) {
            block.addStatement(step(statement));
            block.addStatement(statement);
            descend(statement);
        }
    }

    /**
     * Whether the block already carries the steps: its first statement is a step call on the hook. A block that
     * starts with the script's own {@code __dp.step(…)} — the author writing the hook's name — is left as it is
     * rather than instrumented (it would not run outside a debug session anyway).
     */
    private static boolean instrumented(BlockStatement block) {
        List<Statement> statements = block.getStatements();
        return !statements.isEmpty() && isStep(statements.get(0));
    }

    private static boolean isStep(Statement statement) {
        if (!(statement instanceof ExpressionStatement)) {
            return false;
        }
        Expression expression = ((ExpressionStatement) statement).getExpression();
        if (!(expression instanceof MethodCallExpression)) {
            return false;
        }
        MethodCallExpression call = (MethodCallExpression) expression;
        return STEP_METHOD.equals(call.getMethodAsString())
                && call.getObjectExpression() instanceof VariableExpression
                && HOOK_VARIABLE.equals(((VariableExpression) call.getObjectExpression()).getName());
    }

    /** The step call placed before the statement, at the statement's own position. */
    private static Statement step(Statement statement) {
        int line = statement.getLineNumber();
        MethodCallExpression call = new MethodCallExpression(new VariableExpression(HOOK_VARIABLE), STEP_METHOD,
                new TupleExpression(new ConstantExpression(line < 1 ? 0 : line, true)));
        call.setImplicitThis(false);
        // the call sits at the statement's position, so a failure inside the hook is placed where the statement is
        call.setLineNumber(line);
        call.setColumnNumber(statement.getColumnNumber());
        call.setLastLineNumber(line);
        call.setLastColumnNumber(statement.getColumnNumber());
        ExpressionStatement step = new ExpressionStatement(call);
        step.setSourcePosition(statement);
        return step;
    }

    /** The statements nested in this one: its sub-statements through their parents' setters, and its closures. */
    private static void descend(Statement statement) {
        if (statement instanceof IfStatement) {
            IfStatement ifStatement = (IfStatement) statement;
            wrap(ifStatement.getIfBlock(), ifStatement::setIfBlock);
            wrap(ifStatement.getElseBlock(), ifStatement::setElseBlock);
        } else if (statement instanceof ForStatement) {
            ForStatement forStatement = (ForStatement) statement;
            wrap(forStatement.getLoopBlock(), forStatement::setLoopBlock);
        } else if (statement instanceof WhileStatement) {
            WhileStatement whileStatement = (WhileStatement) statement;
            wrap(whileStatement.getLoopBlock(), whileStatement::setLoopBlock);
        } else if (statement instanceof DoWhileStatement) {
            DoWhileStatement doWhile = (DoWhileStatement) statement;
            wrap(doWhile.getLoopBlock(), doWhile::setLoopBlock);
        } else if (statement instanceof TryCatchStatement) {
            TryCatchStatement tryStatement = (TryCatchStatement) statement;
            wrap(tryStatement.getTryStatement(), tryStatement::setTryStatement);
            for (CatchStatement catchStatement : tryStatement.getCatchStatements()) {
                wrap(catchStatement.getCode(), catchStatement::setCode);
            }
            wrap(tryStatement.getFinallyStatement(), tryStatement::setFinallyStatement);
        } else if (statement instanceof SwitchStatement) {
            SwitchStatement switchStatement = (SwitchStatement) statement;
            for (CaseStatement caseStatement : switchStatement.getCaseStatements()) {
                wrap(caseStatement.getCode(), caseStatement::setCode);
            }
            wrap(switchStatement.getDefaultStatement(), switchStatement::setDefaultStatement);
        } else if (statement instanceof SynchronizedStatement) {
            SynchronizedStatement synchronizedStatement = (SynchronizedStatement) statement;
            wrap(synchronizedStatement.getCode(), synchronizedStatement::setCode);
        }
        // the closures anywhere in the statement's expressions: their code is a block of its own
        statement.visit(new ClosureFinder());
    }

    /**
     * A nested statement that is not a block yet becomes one, put back through the parent's setter — the step
     * needs a place before the statement; a block is instrumented where it is.
     */
    private static void wrap(Statement nested, Consumer<Statement> setter) {
        if (null == nested) {
            return;
        }
        if (nested instanceof BlockStatement) {
            instrument((BlockStatement) nested);
            return;
        }
        BlockStatement block = new BlockStatement();
        block.setSourcePosition(nested);
        block.addStatement(nested);
        setter.accept(block);
        instrument(block);
    }

    /** Walks an expression tree and instruments every closure's code it meets. */
    private static final class ClosureFinder extends CodeVisitorSupport {
        @Override
        public void visitClosureExpression(ClosureExpression expression) {
            super.visitClosureExpression(expression);
            // a closure's code is a block; an empty closure { -> } has an empty one
            if (expression.getCode() instanceof BlockStatement) {
                instrument((BlockStatement) expression.getCode());
            }
        }
    }
}
