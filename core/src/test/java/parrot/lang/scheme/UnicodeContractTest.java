package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnicodeContractTest {
    private String eval(String s) { return new Engine().evaluate("unicode-contract.ss","(import (rnrs) (rnrs mutable-strings)) "+s).value.toString(); }
    private void yes(String s) { assertEquals("#t",eval(s),s); }
    @Test void everyUnicodeProcedureChecksArityAndAllArgumentTypes() {
        for(String name:new String[]{"char-upcase","char-downcase","char-titlecase","char-foldcase","char-alphabetic?",
                "char-numeric?","char-whitespace?","char-upper-case?","char-lower-case?","char-title-case?","char-general-category",
                "string-upcase","string-downcase","string-titlecase","string-foldcase","string-normalize-nfd",
                "string-normalize-nfkd","string-normalize-nfc","string-normalize-nfkc"}) {
            for(String args:new String[]{"","#f","#f #f"})yes("(guard (c ((assertion-violation? c) #t) (else #f)) ("+name+" "+args+") #f)");
        }
        for(String prefix:new String[]{"char","string"})for(String op:new String[]{"=?","<?",">?","<=?",">=?"}) {
            String valid=prefix.equals("char")?"#\\a":"\"a\"";
            for(String args:new String[]{"",valid,"#f "+valid,valid+" #f",valid+" "+valid+" #f"})
                yes("(guard (c ((assertion-violation? c) #t) (else #f)) ("+prefix+"-ci"+op+" "+args+") #f)");
        }
    }
    @Test void everyStringTransformationReturnsDetachedMutableStorage() {
        for(String name:new String[]{"string-upcase","string-downcase","string-titlecase","string-foldcase",
                "string-normalize-nfd","string-normalize-nfkd","string-normalize-nfc","string-normalize-nfkc"})
            yes("(let* ((source (string #\\a #\\b)) (result ("+name+" source))) "
                +"(string-set! result 0 #\\z) (and (string=? source \"ab\") "
                +"(begin (string-set! source 1 #\\x) (not (char=? (string-ref result 1) #\\x)))))");
    }
    @Test void normalizationSatisfiesCanonicalCompatibilityAndIdempotenceIdentities() {
        yes("(for-all (lambda (s) (and (string=? (string-normalize-nfc (string-normalize-nfd s)) (string-normalize-nfc s)) "
            +"(string=? (string-normalize-nfd (string-normalize-nfc s)) (string-normalize-nfd s)) "
            +"(string=? (string-normalize-nfkc (string-normalize-nfkd s)) (string-normalize-nfkc s)) "
            +"(string=? (string-normalize-nfkd (string-normalize-nfkc s)) (string-normalize-nfkd s)))) "
            +"(list \"\" \"e\\x301;\" \"\\x212B;\" \"\\xFB03;\" \"\\x1100;\\x1161;\\x11A8;\" \"\\x1F600;\\xFF21;\"))");
        assertEquals("((65 778 769) (506) (65 778 769) (506))",eval("(map "
            +"(lambda (f) (map char->integer (string->list (f \"A\\x30A;\\x301;\")))) "
            +"(list string-normalize-nfd string-normalize-nfc string-normalize-nfkd string-normalize-nfkc))"));
    }
    @Test void characterAndStringFoldingHaveDistinctExpansionAndNoImplicitNormalization() {
        assertEquals("(223 (115 115) #f #t #f #t #t)",eval("(list (char->integer (char-foldcase #\\xDF)) "
            +"(map char->integer (string->list (string-foldcase \"\\xDF;\"))) (char-ci=? #\\xDF #\\s) "
            +"(string-ci=? \"\\xDF;\" \"SS\") (string-ci=? \"\\xE9;\" \"e\\x301;\") "
            +"(char-ci<? #\\xE000 #\\x10000) (string-ci<? \"\\xE000;\" \"\\x10000;\"))"));
    }
}
