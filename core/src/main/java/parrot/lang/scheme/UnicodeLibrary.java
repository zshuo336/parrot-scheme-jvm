package parrot.lang.scheme;

import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.lang.UProperty;
import com.ibm.icu.text.BreakIterator;
import com.ibm.icu.text.CaseMap;
import com.ibm.icu.text.Normalizer2;
import com.ibm.icu.text.RuleBasedBreakIterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import java.util.function.UnaryOperator;

/** Pinned ICU data makes Unicode behavior independent of the JDK and Android OS. */
final class UnicodeLibrary {
    static final String VERSION = "15.1.0.0";
    private static final BreakIterator WORDS = defaultWords();
    private UnicodeLibrary() {}
    private static BreakIterator defaultWords() {
        String rules = BreakIterator.getWordInstance(Locale.ROOT).toString();
        String tailored = "$MidLetter=[\\p{Word_Break=MidLetter}-[\\:\\uFE55\\uFF1A]];";
        if (!rules.contains(tailored)) throw new IllegalStateException("Unexpected pinned ICU word rules");
        // ICU root tailors colons; R6RS uses the locale-independent UAX29 MidLetter rule.
        return new RuleBasedBreakIterator(rules.replace(tailored, "$MidLetter=[\\p{Word_Break=MidLetter}];"));
    }
    static void install(Map<String,Value.Procedure> b) {
        if (!VERSION.equals(UCharacter.getUnicodeVersion().toString()))
            throw new IllegalStateException("Unexpected Unicode data version");
        characterMap(b,"char-upcase",UCharacter::toUpperCase);
        characterMap(b,"char-downcase",UCharacter::toLowerCase);
        characterMap(b,"char-titlecase",UCharacter::toTitleCase);
        characterMap(b,"char-foldcase",cp -> UCharacter.foldCase(cp,true));
        predicate(b,"char-alphabetic?",cp -> UCharacter.hasBinaryProperty(cp,UProperty.ALPHABETIC));
        predicate(b,"char-numeric?",cp -> UCharacter.getUnicodeNumericValue(cp) != UCharacter.NO_NUMERIC_VALUE);
        predicate(b,"char-whitespace?",cp -> UCharacter.hasBinaryProperty(cp,UProperty.WHITE_SPACE));
        predicate(b,"char-upper-case?",cp -> UCharacter.hasBinaryProperty(cp,UProperty.UPPERCASE));
        predicate(b,"char-lower-case?",cp -> UCharacter.hasBinaryProperty(cp,UProperty.LOWERCASE));
        predicate(b,"char-title-case?",UCharacter::isTitleCase);
        b.put("char-general-category",new Primitives.Native(1,1,(a,s) -> new Value.Sym(
            UCharacter.getPropertyValueName(UProperty.GENERAL_CATEGORY,UCharacter.getType(character(a.get(0),s)),UProperty.NameChoice.SHORT))));
        stringMap(b,"string-upcase",text -> UCharacter.toUpperCase(Locale.ROOT,text));
        stringMap(b,"string-downcase",text -> UCharacter.toLowerCase(Locale.ROOT,text));
        stringMap(b,"string-titlecase",text -> CaseMap.toTitle().adjustToCased()
            .apply(Locale.ROOT,(BreakIterator) WORDS.clone(),text));
        stringMap(b,"string-foldcase",UnicodeLibrary::fold);
        stringMap(b,"string-normalize-nfd",Normalizer2.getNFDInstance()::normalize);
        stringMap(b,"string-normalize-nfkd",Normalizer2.getNFKDInstance()::normalize);
        stringMap(b,"string-normalize-nfc",Normalizer2.getNFCInstance()::normalize);
        stringMap(b,"string-normalize-nfkc",Normalizer2.getNFKCInstance()::normalize);
        for (boolean chars : List.of(false,true)) for (String op : List.of("=?","<?",">?","<=?",">=?")) {
            b.put((chars ? "char-ci" : "string-ci")+op,new Primitives.Native(2,Integer.MAX_VALUE,(a,s) -> {
                boolean result = true; String previous = null;
                for (Value value : a) {
                    String next = chars ? new String(Character.toChars(UCharacter.foldCase(character(value,s),true))) : fold(string(value,s));
                    if (previous != null) {
                        int comparison = Primitives.scalarCompare(previous,next);
                        result &= op.equals("=?") ? comparison==0 : op.equals("<?") ? comparison<0
                            : op.equals(">?") ? comparison>0 : op.equals("<=?") ? comparison<=0 : comparison>=0;
                    }
                    previous = next;
                }
                return Value.bool(result);
            }));
        }
    }
    static String fold(String text) {
        RuntimeCosts.unicode(text.codePointCount(0, text.length()), false);
        return UCharacter.foldCase(text,true);
    }
    static String string(Value value,Source.Span span) {
        if (!(value instanceof Value.Str)) throw new Source.Error("assertion","Expected string",span);
        Value.Str string = (Value.Str)value;
        if (string.length()>1_048_576) throw new Source.Error("restriction","Unicode input size limit exceeded",span);
        return string.text();
    }
    private static int character(Value value,Source.Span span) {
        if (!(value instanceof Value.Chr)) throw new Source.Error("assertion","Expected character",span);
        return ((Value.Chr)value).scalar;
    }
    private static void characterMap(Map<String,Value.Procedure> b,String name,IntUnaryOperator operation) {
        b.put(name,new Primitives.Native(1,1,(a,s) -> new Value.Chr(operation.applyAsInt(character(a.get(0),s)))));
    }
    private static void predicate(Map<String,Value.Procedure> b,String name,IntPredicate operation) {
        b.put(name,new Primitives.Native(1,1,(a,s) -> Value.bool(operation.test(character(a.get(0),s)))));
    }
    private static void stringMap(Map<String,Value.Procedure> b,String name,UnaryOperator<String> operation) {
        b.put(name,new Primitives.Native(1,1,(a,s) -> {
            Value value = a.get(0);
            if (!(value instanceof Value.Str)) throw new Source.Error("assertion","Expected string",s);
            RuntimeCosts.unicode(((Value.Str)value).length(), name.startsWith("string-normalize-"));
            String result = operation.apply(string(value,s));
            if (result.length()>2_097_152 || result.codePointCount(0,result.length())>1_048_576)
                throw new Source.Error("restriction","Unicode result size limit exceeded",s);
            return new Value.Str(result,true);
        }));
    }
}
