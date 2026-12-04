package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BytevectorLibraryTest {
    private String eval(String source) { return new Engine().evaluate("bytes.ss", source).value.toString(); }
    @Test void signedAndUnsignedIntegersRespectEndiannessAndBounds() {
        assertEquals("(4660 13330 -1 255)", eval("(define b (make-bytevector 4 255)) "
            + "(bytevector-u16-set! b 0 #x1234 (endianness big)) "
            + "(list (bytevector-u16-ref b 0 (endianness big)) (bytevector-u16-ref b 0 (endianness little)) (bytevector-s8-ref b 3) (bytevector-u8-ref b 3))"));
        assertEquals("(18446744073709551615 -1)", eval("(list (bytevector-u64-ref '#vu8(255 255 255 255 255 255 255 255) 0 (endianness big)) "
            + "(bytevector-s64-ref '#vu8(255 255 255 255 255 255 255 255) 0 (endianness big)))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (bytevector-s8-set! (make-bytevector 1) 0 128))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (bytevector-u16-native-ref (make-bytevector 4) 1))"));
    }
    @Test void genericIntegerFieldsAndListConversionsRoundTrip() {
        assertEquals("(123456789 -123456789)", eval("(define b (make-bytevector 20)) "
            + "(bytevector-uint-set! b 0 123456789 (endianness little) 10) "
            + "(bytevector-sint-set! b 10 -123456789 (endianness big) 10) "
            + "(list (bytevector-uint-ref b 0 (endianness little) 10) (bytevector-sint-ref b 10 (endianness big) 10))"));
        assertEquals("(-32768 -1 0 32767)", eval("(bytevector->sint-list (sint-list->bytevector '(-32768 -1 0 32767) (endianness little) 2) (endianness little) 2)"));
        assertEquals("#vu8(1 2 255)", eval("(u8-list->bytevector '(1 2 255))"));
    }
    @Test void overlappingCopyUsesTheOriginalSourceBytes() {
        assertEquals("#vu8(1 1 2 3 4)", eval("(define b (u8-list->bytevector '(1 2 3 4 5))) (bytevector-copy! b 0 b 1 4) b"));
        assertEquals("#vu8(2 3 4 5 5)", eval("(define b (u8-list->bytevector '(1 2 3 4 5))) (bytevector-copy! b 1 b 0 4) b"));
        assertEquals("#vu8(255 255)", eval("(define b (make-bytevector 2)) (bytevector-fill! b -1) b"));
    }
    @Test void ieeeFieldsPreserveNegativeZeroAndSupportUnalignedNonNativeAccess() {
        assertEquals("(-0.0 1.5)", eval("(define b (make-bytevector 20)) "
            + "(bytevector-ieee-double-set! b 1 -0.0 (endianness little)) "
            + "(bytevector-ieee-single-set! b 9 1.5 (endianness big)) "
            + "(list (bytevector-ieee-double-ref b 1 (endianness little)) (bytevector-ieee-single-ref b 9 (endianness big)))"));
    }
    @Test void utfEncodingPreservesSupplementaryScalarsAndBomPolicies() {
        assertEquals("#t", eval("(define text \"A\\x1f600;B\") "
            + "(and (string=? text (utf8->string (string->utf8 text))) "
            + "(string=? text (utf16->string (string->utf16 text (endianness little)) (endianness little))) "
            + "(string=? text (utf32->string (string->utf32 text (endianness big)) (endianness big))))"));
        assertEquals("(65)", eval("(map char->integer (string->list (utf16->string '#vu8(255 254 65 0) (endianness big))))"));
        assertEquals("(65279 65)", eval("(map char->integer (string->list (utf16->string '#vu8(255 254 65 0) (endianness little) #t)))"));
        assertEquals("(65279 65)", eval("(map char->integer (string->list (utf32->string '#vu8(0 0 254 255 0 0 0 65) (endianness big) #t)))"));
    }
    @Test void malformedUtfAndInvalidFieldsHaveExplicitBehavior() {
        assertEquals("(65533)", eval("(map char->integer (string->list (utf8->string '#vu8(255))))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (bytevector-u32-ref (make-bytevector 2) 0 (endianness big)))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (bytevector-u16-set! '#vu8(0 0) 0 1 (endianness big)))"));
        assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t)) (bytevector-uint-ref '#vu8(0) 0 'unknown 1))"));
        assertEquals("(65)", eval("(map char->integer (string->list (utf32->string '#vu8(0 0 0 65) (endianness big) 'mandatory)))"));
    }
}
