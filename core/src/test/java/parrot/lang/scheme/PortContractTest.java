package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PortContractTest {
    private static final String PREFIX="(import (rnrs) (rnrs mutable-strings)) ";
    private String eval(String source) { return new Engine().evaluate("port-contract.ss",PREFIX+source).value.toString(); }
    private void yes(String source) { assertEquals("#t",eval(source)); }
    @Test void everyPortProcedureChecksItsPublicArityBeforeIo() {
        String[] signatures={
            "eof-object:0:0","eof-object?:1:1","port?:1:1","input-port?:1:1","output-port?:1:1",
            "textual-port?:1:1","binary-port?:1:1","port-transcoder:1:1","transcoded-port:2:2",
            "port-has-port-position?:1:1","port-position:1:1","port-has-set-port-position!?:1:1","set-port-position!:2:2",
            "close-port:1:1","call-with-port:2:2","buffer-mode?:1:1","output-port-buffer-mode:1:1","port-eof?:1:1",
            "open-file-input-port:1:4","open-bytevector-input-port:1:2","open-string-input-port:1:1",
            "standard-input-port:0:0","current-input-port:0:0","make-custom-binary-input-port:5:5","make-custom-textual-input-port:5:5",
            "get-u8:1:1","lookahead-u8:1:1","get-bytevector-n:2:2","get-bytevector-n!:4:4","get-bytevector-some:1:1","get-bytevector-all:1:1",
            "get-char:1:1","lookahead-char:1:1","get-string-n:2:2","get-string-n!:4:4","get-string-all:1:1","get-line:1:1","get-datum:1:1",
            "flush-output-port:1:1","open-file-output-port:1:4","open-bytevector-output-port:0:1","call-with-bytevector-output-port:1:2",
            "open-string-output-port:0:0","call-with-string-output-port:1:1","standard-output-port:0:0","standard-error-port:0:0",
            "current-output-port:0:0","current-error-port:0:0","make-custom-binary-output-port:5:5","make-custom-textual-output-port:5:5",
            "put-u8:2:2","put-bytevector:2:4","put-char:2:2","put-string:2:4","put-datum:2:2",
            "open-file-input/output-port:1:4","make-custom-binary-input/output-port:6:6","make-custom-textual-input/output-port:6:6",
            "open-input-file:1:1","open-output-file:1:1","close-input-port:1:1","close-output-port:1:1",
            "read-char:0:1","peek-char:0:1","read:0:1","write-char:1:2","newline:0:1","display:1:2","write:1:2",
            "call-with-input-file:2:2","call-with-output-file:2:2","with-input-from-file:2:2","with-output-to-file:2:2",
            "file-exists?:1:1","delete-file:1:1"
        };
        for(String row:signatures) {
            String[] parts=row.split(":"); int minimum=Integer.parseInt(parts[1]),maximum=Integer.parseInt(parts[2]);
            for(int n:new int[]{minimum-1,maximum+1})if(n>=0) {
                String args=String.join(" ",java.util.Collections.nCopies(n,"#f"));
                assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t) (else #f)) ("+parts[0]+" "+args+") #f)"),row+" arity="+n);
            }
        }
    }
    @Test void identityAndDirectionPredicatesAcceptClosedPortsAndArbitraryObjects() {
        yes("(let-values (((b extract-b) (open-bytevector-output-port)) ((t extract-t) (open-string-output-port))) "
            +"(let ((i (open-string-input-port \"\"))) (close-port b) (close-port t) (close-port i) "
            +"(and (for-all (lambda (x) (and (not (port? x)) (not (input-port? x)) (not (output-port? x)))) "
            +"(list #f 0 '() \"x\" (eof-object))) (port? b) (output-port? b) (binary-port? b) "
            +"(textual-port? t) (input-port? i) (not (output-port? i)) (not (port-transcoder i)))))");
    }
    @Test void nonPortsAndWrongKindsAreRejectedByAllReadWriteFamilies() {
        String[] calls={"(textual-port? p)","(binary-port? p)","(port-transcoder p)","(port-position p)",
            "(port-has-port-position? p)","(port-has-set-port-position!? p)","(set-port-position! p 0)","(close-port p)",
            "(close-input-port p)","(close-output-port p)","(port-eof? p)","(output-port-buffer-mode p)","(flush-output-port p)",
            "(get-u8 p)","(lookahead-u8 p)","(get-bytevector-n p 1)","(get-bytevector-n! p (make-bytevector 1) 0 1)",
            "(get-bytevector-some p)","(get-bytevector-all p)","(get-char p)","(lookahead-char p)","(get-string-n p 1)",
            "(get-string-n! p (make-string 1) 0 1)","(get-string-all p)","(get-line p)","(get-datum p)",
            "(put-u8 p 1)","(put-bytevector p #vu8(1))","(put-char p #\\a)","(put-string p \"a\")","(put-datum p 1)",
            "(read p)","(read-char p)","(peek-char p)","(write-char #\\a p)","(newline p)","(display 1 p)","(write 1 p)"};
        for(String call:calls)yes("(let ((p #f)) (guard (c ((assertion-violation? c) #t) (else #f)) "+call+" #f))");
        for(String call:new String[]{"(get-u8 p)","(lookahead-u8 p)","(get-bytevector-n p 0)","(get-bytevector-all p)","(get-bytevector-some p)"})
            yes("(let ((p (open-string-input-port \"A\"))) (guard (c ((assertion-violation? c) #t) (else #f)) "+call+" #f))");
        for(String call:new String[]{"(get-char p)","(lookahead-char p)","(get-string-n p 0)","(get-string-all p)","(get-line p)","(get-datum p)"})
            yes("(let ((p (open-bytevector-input-port #vu8(65)))) (guard (c ((assertion-violation? c) #t) (else #f)) "+call+" #f))");
    }
    @Test void everyCustomConstructorValidatesEveryCallbackSlotBeforeInvocation() {
        for(boolean textual:new boolean[]{false,true})for(String direction:new String[]{"input","output","input/output"}) {
            boolean both=direction.equals("input/output"); int count=both ? 6 : 5;
            for(int invalid=0;invalid<count;invalid++) {
                String[] args=new String[count];args[0]="\"contract\"";
                for(int i=1;i<count;i++)args[i]=i<= (both ? 2 : 1) ? "(lambda args (raise 'unexpected))" : "#f";
                args[invalid]="17";
                yes("(guard (c ((assertion-violation? c) #t) (else #f)) (make-custom-"+(textual ? "textual" : "binary")
                    +"-"+direction+"-port "+String.join(" ",args)+") #f)");
            }
        }
    }
    @Test void allMemoryOutputSlicesMatchIndependentScalarAndByteRanges() {
        int[] scalars={65,0x1f600,0,0x301,0x10ffff};
        String text=new String(scalars,0,scalars.length);
        String literal=new Value.Str(text,false).toString();
        for(int start=0;start<=scalars.length;start++)for(int count=0;count<=scalars.length-start;count++) {
            String expected=new Value.Str(new String(scalars,start,count),false).toString();
            assertEquals(expected,eval("(let-values (((p extract) (open-string-output-port))) (put-string p "+literal+" "+start+" "+count+") (extract))"));
            StringBuilder expectedBytes=new StringBuilder("#vu8(");
            for(int i=start;i<start+count;i++)expectedBytes.append(i==start ? "" : " ").append(i*50);
            expectedBytes.append(")");
            assertEquals(expectedBytes.toString(),eval("(let-values (((p extract) (open-bytevector-output-port))) (put-bytevector p #vu8(0 50 100 150 200) "+start+" "+count+") (extract))"));
        }
    }
    @Test void inputBuffersPartialCountsAndEofMatchIndependentBoundaryModel() {
        for(int available=0;available<=5;available++)for(int requested=0;requested<=7;requested++) {
            String result=eval("(define p (open-string-input-port (make-string "+available+" #\\a))) "
                +"(define b (make-string 9 #\\.)) (define n (get-string-n! p b 1 "+requested+")) "
                +"(list (if (eof-object? n) 'eof n) b (port-eof? p))");
            int read=Math.min(available,requested);
            String count=available==0&&requested>0 ? "eof" : Integer.toString(read);
            String buffer="."+"a".repeat(read)+".".repeat(8-read);
            assertEquals("("+count+" "+new Value.Str(buffer,false)+" "+(read==available ? "#t" : "#f")+")",result);
        }
    }
    @Test void extractionReturnsFreshMutableObjectsAndResetsThePort() {
        yes("(let-values (((p extract) (open-string-output-port))) "
            +"(put-string p \"abc\") (let ((a (extract))) (string-set! a 0 #\\z) "
            +"(put-string p \"def\") (let ((b (extract))) (and (string=? a \"zbc\") (string=? b \"def\") "
            +"(not (eq? a b)) (= (port-position p) 0) (string=? (extract) \"\")))))");
        yes("(let-values (((p extract) (open-bytevector-output-port))) (put-u8 p 7) "
            +"(let ((a (extract))) (bytevector-u8-set! a 0 9) (put-u8 p 8) "
            +"(let ((b (extract))) (and (equal? a #vu8(9)) (equal? b #vu8(8)) (not (eq? a b)) "
            +"(= (port-position p) 0) (= (bytevector-length (extract)) 0)))))");
    }
    @Test void callWithPortKeepsZeroManyValuesAndClosesOnlyOnNormalReturn() {
        yes("(and (null? (call-with-values (lambda () (call-with-port (open-string-input-port \"\") (lambda (p) (values)))) list)) "
            +"(equal? (call-with-values (lambda () (call-with-port (open-string-input-port \"\") (lambda (p) (values 1 2 3)))) list) '(1 2 3)) "
            +"(let ((p (open-string-input-port \"A\"))) (guard (c (else #f)) "
            +"(call/cc (lambda (escape) (call-with-port p (lambda (p) (escape 'done)))))) (char=? (get-char p) #\\A)))");
    }
    @Test void eofAndNoProgressReadsReturnTheSpecifiedDistinctResults() {
        yes("(define p (open-bytevector-input-port #vu8(1 2 3))) "
            +"(define a (get-bytevector-some p)) (define b (get-bytevector-all p)) "
            +"(and (positive? (bytevector-length a)) "
            +"(equal? (append (bytevector->u8-list a) (if (eof-object? b) '() (bytevector->u8-list b))) '(1 2 3)) "
            +"(eof-object? (get-bytevector-some p)) (eof-object? (get-bytevector-all p)) "
            +"(= 0 (bytevector-length (get-bytevector-n p 0))) (eof-object? (get-u8 p)) "
            +"(eof-object? (lookahead-u8 p)) (port-eof? p))");
    }
    @Test void standardAndCurrentPortsHaveTheRequiredKindsAndModes() {
        yes("(and (binary-port? (standard-input-port)) (input-port? (standard-input-port)) "
            +"(binary-port? (standard-output-port)) (output-port? (standard-output-port)) "
            +"(binary-port? (standard-error-port)) (output-port? (standard-error-port)) "
            +"(textual-port? (current-input-port)) (textual-port? (current-output-port)) (textual-port? (current-error-port)) "
            +"(buffer-mode? (output-port-buffer-mode (standard-output-port))) "
            +"(buffer-mode? (output-port-buffer-mode (current-error-port))) "
            +"(not (buffer-mode? 'invalid)) (not (buffer-mode? \"none\")))");
    }
}
