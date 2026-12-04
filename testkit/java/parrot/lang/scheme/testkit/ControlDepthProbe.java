package parrot.lang.scheme.testkit;

import java.util.List;
import java.util.Map;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.Source;

public final class ControlDepthProbe {
    private ControlDepthProbe() {}
    private static void check(Engine engine,String expression,String expected) {
        String actual=Engine.write(engine.evaluate("depth-probe.ss","(import (rnrs)) "+expression).value);
        if(!expected.equals(actual))throw new AssertionError(expected+" != "+actual);
    }
    public static String[] verify() {
        try(Engine engine=new Engine()) {
            check(engine,"(let loop ((n 5000)) (if (zero? n) 0 (+ 1 (loop (- n 1)))))","5000");
            check(engine,"(let loop ((n 5000)) (if (zero? n) (raise-continuable 42) "
                +"(with-exception-handler (lambda (c) c) (lambda () (loop (- n 1))))))","42");
            check(engine,"(let ((entered 0) (left 0)) (let loop ((n 5000)) (unless (zero? n) "
                +"(dynamic-wind (lambda () (set! entered (+ entered 1))) (lambda () (loop (- n 1))) "
                +"(lambda () (set! left (+ left 1)))))) (list entered left))","(5000 5000)");
            check(engine,"(call-with-values (lambda () (let loop ((n 5000)) (if (zero? n) "
                +"(values 20 22) (call-with-values (lambda () (loop (- n 1))) values)))) +)","42");
            check(engine,"(let ((saved #f) (again #t)) (let ((answer (let loop ((n 5000)) "
                +"(if (zero? n) (call/cc (lambda (k) (set! saved k) 0)) (+ 1 (loop (- n 1))))))) "
                +"(if again (begin (set! again #f) (saved 42)) answer)))","5042");
            check(engine,"(guard (c ((assertion-violation? c) 42)) (let loop ((n 5000)) "
                +"(if (zero? n) (car 1) (+ 1 (loop (- n 1))))))","42");
        }
        try(Engine engine=new Engine(text->{},Map.of(),List.of(),new ResourceLimits(16L<<20,1L<<20,1L<<20))) {
            boolean limited=false;
            try { check(engine,"(guard (c (else 'swallowed)) (let loop () (+ 1 (loop))))","never"); }
            catch(Source.Error failure) { limited=failure.code.equals("resource")&&failure.detail.contains("Allocation"); }
            if(!limited)throw new AssertionError("Control growth bypassed allocation budget");
            check(engine,"42","42");
        }
        return new String[]{"non-tail","handlers","wind","values","continuation","deep-condition","allocation-retirement"};
    }
    public static void main(String[] args) {
        System.out.println("control-depth-probe: "+verify().length+" passed");
    }
}
