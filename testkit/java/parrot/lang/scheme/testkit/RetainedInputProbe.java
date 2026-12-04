package parrot.lang.scheme.testkit;

import parrot.lang.scheme.Engine;
import parrot.lang.scheme.Source;

public final class RetainedInputProbe {
    private RetainedInputProbe() {}
    private static String macro(String output) {
        return "(define-syntax m (let ((saved #f)) (lambda (stx) (syntax-case stx () "
            + "((_ id) (if saved (with-syntax ((old saved)) #'" + output + ") "
            + "(begin (set! saved #'id) #'0))))))) ";
    }
    private static void check(Engine engine,String source,String expected) {
        String actual=Engine.write(engine.evaluate("retained-probe.ss","(import (rnrs)) " + source).value);
        if(!actual.equals(expected))throw new AssertionError(expected+" != "+actual);
    }
    public static String[] verify() {
        try(Engine engine=new Engine()) {
            check(engine,"(let ((x 99)) "+macro("(let ((old 42)) id)")+"(m x) (m x))","42");
            check(engine,"(let ((x 99)) "+macro("(let ((id 42)) old)")+"(m x) (m x))","42");
            check(engine,"(let ((x 42)) "+macro("old")+"(m x) (let ((x 99)) (m x)))","42");
            check(engine,"(let ((x 99)) "+macro("(let-syntax ((old (identifier-syntax 42))) id)")+"(m x) (m x))","42");
            check(engine,"(let ((x 99)) "+macro("(let () (define-record-type (old make-r r?) (fields)) "
                +"(eq? (record-type-descriptor old) (record-type-descriptor id)))")+"(m x) (m x))","#t");
            for(String declaration:new String[]{"(define old 42)","(define (old) 42)",
                    "(define-syntax old (identifier-syntax 42))","(define-record-type (old make-r r?) (fields))",
                    "(define-enumeration old (red) colors)"}) {
                boolean rejected=false;
                try { check(engine,macro("(begin "+declaration+")")+"(m list) (m list)","0"); }
                catch(Source.Error failure) { rejected=failure.code.equals("compile")||failure.code.equals("syntax"); }
                if(!rejected)throw new AssertionError("Imported binding was redefined: "+declaration);
            }
            check(engine,"(let ((x 99)) "+macro("(let ((old 42)) id)")
                +"(define-syntax introduce (syntax-rules () ((_) (m x)))) (m x) (introduce))","99");
        }
        return new String[]{"retained-binder","retained-reference","earlier-free-reference",
            "syntax-binding","record-binding","import-conflicts","distinct-marks"};
    }
    public static void main(String[] args) {
        System.out.println("retained-input-probe: "+verify().length+" passed");
    }
}
