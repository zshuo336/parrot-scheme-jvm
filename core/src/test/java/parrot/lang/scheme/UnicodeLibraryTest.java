package parrot.lang.scheme;

import java.util.Locale;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnicodeLibraryTest {
    private String eval(String source) { return new Engine().evaluate("unicode.ss","(import (rnrs)) "+source).value.toString(); }

    @Test void titlecaseUsesDefaultMidLetterIncludingAllColonForms() {
        assertEquals("(\"A:a\" \"A:\u0308a\" \"A\ufe55a\" \"A\uff1aa\" \"A:a:\" \"A:a,A\")", eval("(map string-titlecase "
            + "(list \"a:A\" \"a:\\x308;A\" \"a\\xFE55;A\" \"a\\xFF1A;A\" \"a:a:\" \"a:a,a\"))"));
    }
    @Test void titlecaseKeepsSeparateWordsAndOriginalSigmaContext() {
        assertEquals("(\"A::A\" \"A:1A\" \"A.\u03c2\" \"A:\u03c2\" \"A:\u03c3a\")",
            eval("(map string-titlecase (list \"a::A\" \"a:1A\" \"a.\\x3A3;\" \"a:\\x3A3;\" \"a:\\x3A3;A\"))"));
    }

    @Test void titlecaseSelectsCasedCombiningCharactersAtTheStartOfWords() {
        assertEquals("((921) (921 65) (65 32 921 66) (921 769))", eval("(map "
            + "(lambda (text) (map char->integer (string->list (string-titlecase text)))) "
            + "(list \"\\x345;\" \"\\x345;A\" \"a \\x345;B\" \"\\x345;\\x301;\"))"));
    }
    @Test void titlecaseCombiningSelectionRespectsWordAndCaseIgnorableContext() {
        assertEquals("((65 837 98) (49 921 97) (39 921 65) (769 921 65))", eval("(map "
            + "(lambda (text) (map char->integer (string->list (string-titlecase text)))) "
            + "(list \"a\\x345;B\" \"1\\x345;A\" \"'\\x345;A\" \"\\x301;\\x345;A\"))"));
    }

    @Test void simpleCharacterMappingsDoNotExpandAndFoldTurkicCharactersIndependently() {
        assertEquals("(73 105 73 105 223 223 223 963 963 304 305)",eval("(map char->integer "
            + "(list (char-upcase #\\i) (char-downcase #\\I) (char-titlecase #\\i) (char-foldcase #\\I) "
            + "(char-upcase #\\xDF) (char-titlecase #\\xDF) (char-foldcase #\\xDF) "
            + "(char-foldcase #\\x3A3) (char-foldcase #\\x3C2) (char-foldcase #\\x130) (char-foldcase #\\x131)))"));
        assertEquals("(128512 66560 66600 453)",eval("(map char->integer (list (char-upcase #\\x1F600) "
            + "(char-upcase #\\x10428) (char-downcase #\\x10400) (char-titlecase #\\x1C6)))"));
    }
    @Test void categoriesUseBinaryPropertiesAndIncludeNonDecimalNumericCharacters() {
        assertEquals("(#t #t #t #t #t #t #t #t #f)",eval("(list (char-alphabetic? #\\x345) "
            + "(char-numeric? #\\xBD) (char-numeric? #\\x56DB) (char-whitespace? #\\xA0) "
            + "(char-whitespace? #\\x85) (char-upper-case? #\\x2160) (char-lower-case? #\\xAA) "
            + "(char-title-case? #\\x1C5) (char-title-case? #\\I))"));
        assertEquals("(Ll Zs Cn So Co)",eval("(map char-general-category '(#\\a #\\space #\\x10FFFF #\\x1F600 #\\xE000))"));
    }
    @Test void fullStringCasingHandlesExpansionAndContextualFinalSigma() {
        assertEquals("(\"STRASSE\" \"strasse\" \"i\u0307\" \"I\" \"\u03c3\" \"\u03c7\u03b1\u03bf\u03c3\u03c2\")",
            eval("(list (string-upcase \"Stra\\xDF;e\") (string-foldcase \"Stra\\xDF;e\") "
                + "(string-foldcase \"\\x130;\") (string-upcase \"\\x131;\") "
                + "(string-downcase \"\\x3A3;\") (string-downcase \"\\x3A7;\\x391;\\x39F;\\x3A3;\\x3A3;\"))"));
    }
    @Test void titlecaseUsesUnicodeWordBoundaries() {
        assertEquals("(\"Knock Knock\" \"Who's There?\" \"R6rs\" \"Ss\")",eval("(list "
            + "(string-titlecase \"kNock KNoCK\") (string-titlecase \"who's there?\") "
            + "(string-titlecase \"r6rs\") (string-titlecase \"\\xDF;\"))"));
    }
    @Test void comparisonsFoldFullyAndUseUnicodeScalarOrder() {
        assertEquals("(#t #t #f #t #t #t #t #f #t #f #f #t)",eval("(list "
            + "(char-ci=? #\\x3C2 #\\x3C3 #\\x3A3) (char-ci<=? #\\a #\\A #\\B) "
            + "(char-ci<? #\\z #\\Z) (char-ci>? #\\Z #\\a) (char-ci>=? #\\Z #\\z) "
            + "(string-ci=? \"Stra\\xDF;e\" \"STRASSE\" \"strasse\") (string-ci<=? \"A\" \"a\" \"B\") "
            + "(string-ci<? \"z\" \"Z\") (string-ci>? \"\\x10000;\" \"\\xE000;\") "
            + "(string-ci=? \"\\xE9;\" \"e\\x301;\") (char-ci=? #\\x130 #\\i) (string-ci>=? \"Z\" \"z\"))"));
    }
    @Test void normalizationHandlesCanonicalCompatibilityAndSupplementaryCharacters() {
        assertEquals("(\"e\u0301\" \"\u00e9\" \"ffi\" \"A\" \"\uac01\" \"\ud83d\ude00\")",eval("(list "
            + "(string-normalize-nfd \"\\xE9;\") (string-normalize-nfc \"e\\x301;\") "
            + "(string-normalize-nfkd \"\\xFB03;\") (string-normalize-nfkc \"\\xFF21;\") "
            + "(string-normalize-nfc \"\\x1100;\\x1161;\\x11A8;\") (string-normalize-nfd \"\\x1F600;\"))"));
    }
    @Test void casingIsIndependentOfTheProcessLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals("(\"I\" \"i\" #t)",eval("(list (string-upcase \"i\") (string-downcase \"I\") (string-ci=? \"I\" \"i\"))"));
        } finally { Locale.setDefault(previous); }
    }
    @Test void unicodeResultsAreMutableWithoutModifyingTheInput() {
        assertEquals("(\"ABC\" \"xbc\")",new Engine().evaluate("mutable.ss", "(import (rnrs) (rnrs mutable-strings)) "
            + "(define input \"ABC\") (define result (string-downcase input)) (string-set! result 0 #\\x) (list input result)").value.toString());
    }
    @Test void wrongTypesAndEveryArgumentOfComparisonsAreChecked() {
        for (String expression : new String[]{"(char-upcase 1)","(char-numeric? \"1\")","(string-foldcase 'x)",
                "(char-ci<? #\\z #\\a 1)","(string-ci<? \"z\" \"a\" 1)","(string-normalize-nfc #f)","(char-ci=? #\\a)"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+expression+")"),expression);
    }
    @Test void caseInsensitiveHashUsesTheSameFoldAsComparison() {
        assertEquals("(#t #t 8 1)",eval("(define h (make-hashtable string-ci-hash string-ci=?)) "
            + "(hashtable-set! h \"Stra\\xDF;e\" 7) (hashtable-update! h \"STRASSE\" (lambda (n) (+ n 1)) 0) "
            + "(list (= (string-ci-hash \"Stra\\xDF;e\") (string-ci-hash \"STRASSE\")) "
            + "(= (string-hash \"abc\") (string-hash (string #\\a #\\b #\\c))) "
            + "(hashtable-ref h \"strasse\" #f) (hashtable-size h))"));
    }
}
