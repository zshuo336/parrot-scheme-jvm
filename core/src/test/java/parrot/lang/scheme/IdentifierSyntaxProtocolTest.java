package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IdentifierSyntaxProtocolTest {
    private String eval(String source) {
        try(Engine engine=new Engine()) {
            return engine.evaluate("identifier-protocol.ss","(import (rnrs)) "+source).value.toString();
        }
    }
    private String transform(String form,boolean derived) { return derived ? "(let () "+form+")" : form; }

    @Test void getterNameIsBoundToTheActualKeywordInBothTransformerPaths() {
        for(boolean derived:List.of(false,true)) {
            String form="(identifier-syntax (id 'id) ((set! target value) 'target))";
            assertEquals("name",eval("(define-syntax name "+transform(form,derived)+") name"));
            assertEquals("name",eval("(define-syntax name "+transform(form,derived)+") (set! name 1)"));
        }
    }
    @Test void operatorGetterBindsItsNameAndKeepsEveryArgument() {
        for(boolean derived:List.of(false,true)) {
            String form="(identifier-syntax (self (lambda args (cons 'self args))) ((set! target value) value))";
            assertEquals("(alias 1 2)",eval("(define-syntax alias "+transform(form,derived)+") (alias 1 2)"));
            assertEquals("(alias)",eval("(define-syntax alias "+transform(form,derived)+") (alias)"));
        }
    }
    @Test void setterTargetAndRepeatedListPatternShareTheInputContext() {
        for(boolean derived:List.of(false,true)) {
            String form="(identifier-syntax (_ #f) ((set! target (a ...)) (list 'target a ...)))";
            assertEquals("((items 10 20 30) (items))",eval("(define-syntax items "+transform(form,derived)
                +") (list (set! items (10 20 30)) (set! items ()))"));
        }
    }
    @Test void vectorDottedAndNestedPatternsWorkThroughOrdinaryExpressions() {
        for(boolean derived:List.of(false,true)) {
            for(String[] shape:List.of(
                    new String[]{"#(x ... tail)","(list 'target x ... tail)","#(1 2 3)","(items 1 2 3)"},
                    new String[]{"(first . rest)","(list 'target first 'rest)","(1 . tail)","(items 1 tail)"},
                    new String[]{"((x ...) ...)","(list 'target (list (list x ...) ...))","((1 2) () (3))","(items ((1 2) () (3)))"})) {
                String form="(identifier-syntax (_ #f) ((set! target "+shape[0]+") "+shape[1]+"))";
                assertEquals(shape[3],eval("(define-syntax items "+transform(form,derived)+") (set! items "+shape[2]+")"));
            }
        }
    }
    @Test void targetAndValueCannotIntroduceTheSamePatternVariableTwice() {
        for(boolean derived:List.of(false,true)) {
            String form="(identifier-syntax (_ 0) ((set! same (same ...)) (list same ...)))";
            Source.Error failure=assertThrows(Source.Error.class,()->eval("(define-syntax value "+transform(form,derived)+") 42"));
            assertEquals("syntax",failure.code);
        }
    }
    @Test void settersKeepUseSiteExpressionsAndEvaluateThemOnce() {
        for(boolean derived:List.of(false,true)) {
            String form="(identifier-syntax (_ 0) ((set! target (expr)) (list 'target expr)))";
            assertEquals("((view 7) 1)",eval("(define count 0) (define-syntax view "+transform(form,derived)
                +") (let ((expr 7)) (let ((result (set! view ((begin (set! count (+ count 1)) expr))))) (list result count)))"));
        }
    }
    @Test void exportedAndRenamedMacrosExposeTheUseSiteNameThroughEval() {
        for(boolean derived:List.of(false,true)) {
            String form="(identifier-syntax (id 'id) ((set! target (value)) (list 'target value)))";
            String library="(library (names) (export view) (import (rnrs)) (define-syntax view "+transform(form,derived)+"))";
            try(Engine engine=new Engine(text->{},Map.of("names.sls",library))) {
                assertEquals("(alias (alias 42) alias (alias 9))",engine.evaluate("client.ss",
                    "(import (rnrs) (rnrs eval) (rename (names) (view alias))) "
                    +"(define e (environment '(rnrs) '(rename (names) (view alias)))) "
                    +"(list alias (set! alias (42)) (eval 'alias e) (eval '(set! alias (9)) e))").value.toString());
            }
        }
    }
    @Test void setterTemplatesPreserveMultipleValuesAndTheTailPosition() {
        for(boolean derived:List.of(false,true)) {
            String form="(identifier-syntax (_ 0) ((set! target (a b)) (values a b)))";
            assertEquals("(1 2)",eval("(define-syntax pair "+transform(form,derived)+") (call-with-values (lambda () (set! pair (1 2))) list)"));
            String recur="(identifier-syntax (_ 0) ((set! target (n)) (loop n)))";
            try(Engine engine=new Engine()) {
                Engine.Result result=engine.evaluate("tail.ss","(import (rnrs)) (define-syntax recur "+transform(recur,derived)
                    +") (define (loop n) (if (= n 0) n (set! recur ((- n 1))))) (loop 10000)");
                assertEquals("0",result.value.toString());assertTrue(result.maxFrames<20);
            }
        }
    }
}
