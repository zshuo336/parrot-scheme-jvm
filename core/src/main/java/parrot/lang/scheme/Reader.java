package parrot.lang.scheme;

import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.lang.UCharacterCategory;
import com.ibm.icu.lang.UProperty;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Bounded R6RS reader with pinned Unicode classification. */
public final class Reader {
    private static final int MAX_DEPTH = 128;
    private static final int MAX_SOURCE_BYTES = 1_048_576;
    private static final Map<String,Integer> CHARACTERS = Map.ofEntries(
        Map.entry("nul",0),Map.entry("alarm",7),Map.entry("backspace",8),Map.entry("tab",9),
        Map.entry("linefeed",10),Map.entry("newline",10),Map.entry("vtab",11),Map.entry("page",12),
        Map.entry("return",13),Map.entry("esc",27),Map.entry("space",32),Map.entry("delete",127));
    interface Input {
        int peek(int ahead);
        int take();
    }
    private static final class StringInput implements Input {
        private final String text;
        private int offset;
        StringInput(String text) { this.text = text; }
        public int peek(int ahead) {
            int at = offset;
            while (ahead-- > 0 && at < text.length()) at += Character.charCount(text.codePointAt(at));
            return at == text.length() ? -1 : text.codePointAt(at);
        }
        public int take() { int cp = peek(0); if (cp >= 0) offset += Character.charCount(cp); return cp; }
    }
    private final String name;
    private Source.Identity identity;
    private final Input input;
    private final java.util.concurrent.atomic.AtomicBoolean cancelled;
    private final int maxDepth;
    private int bytes, previous = -1;
    private int line = 1, column = 1;
    public Reader(String name, String text) {
        this(name,text,new java.util.concurrent.atomic.AtomicBoolean(),MAX_DEPTH);
    }
    public Reader(String name,String text,java.util.concurrent.atomic.AtomicBoolean cancelled) {
        this(name,text,cancelled,MAX_DEPTH);
    }
    Reader(String name,String text,java.util.concurrent.atomic.AtomicBoolean cancelled,int maxDepth) {
        this.name = name; this.input = new StringInput(text);
        this.cancelled=java.util.Objects.requireNonNull(cancelled);
        this.maxDepth = Math.min(MAX_DEPTH, Math.max(1, maxDepth));
        checkCancelled();
        for (int i = 0; i < text.length();) {
            checkCancelled();
            char c = text.charAt(i);
            if (Character.isSurrogate(c) && !(Character.isHighSurrogate(c) && i+1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i+1)))) throw error("reader","Unpaired Unicode surrogate");
            int cp = text.codePointAt(i);
            advancePosition(cp);
            i += Character.charCount(cp);
        }
        // Validation did not consume the StringInput. Start parsing at its first scalar.
        bytes = 0;
        line = 1;
        column = 1;
        previous = -1;
        identity=Source.Identity.text(name,text);
        checkCancelled();
    }
    Reader(String name, Input input) { this(name,input,new java.util.concurrent.atomic.AtomicBoolean()); }
    Reader(String name,Input input,java.util.concurrent.atomic.AtomicBoolean cancelled) {
        this.name=name; this.input=input; this.cancelled=java.util.Objects.requireNonNull(cancelled);
        this.maxDepth=MAX_DEPTH;
    }
    private ResourceBudget.Scope standaloneScope() {
        if (ResourceBudget.current() != null) return null;
        ResourceBudget resources = new ResourceBudget(ResourceLimits.DEFAULT, span(bytes, bytes, line, column));
        return ResourceBudget.enter(resources, resources::fallback);
    }
    public java.util.Optional<Datum> readNext() {
        try (ResourceBudget.Scope ignored = standaloneScope()) {
            checkCancelled();
            skipSpace(0);
            java.util.Optional<Datum> result=end() ? java.util.Optional.empty() : java.util.Optional.of(read(0));
            checkCancelled(); return result;
        }
    }
    public List<Datum> readAll() {
        try (ResourceBudget.Scope ignored = standaloneScope()) {
            checkCancelled();
            List<Datum> result = new ArrayList<>(); skipSpace(0);
            while (!end()) { result.add(read(0)); skipSpace(0); }
            checkCancelled();
            return List.copyOf(result);
        }
    }
    /** Bounded read-only parsing for editor tools outside an Engine session. */
    public static List<Datum> readAll(String name, String text, ResourceLimits limits) {
        ResourceBudget budget = new ResourceBudget(java.util.Objects.requireNonNull(limits), new Source.Span(name, 0, 0, 1, 1));
        try (ResourceBudget.Scope ignored = ResourceBudget.enter(budget, budget::fallback)) {
            return new Reader(name, text).readAll();
        }
    }
    /** Parses exactly one datum for host boundaries that carry a value as text. */
    public static Value readDatum(String name, String text, ResourceLimits limits) {
        List<Datum> parsed = readAll(name, text, limits);
        if (parsed.size() != 1)
            throw new IllegalArgumentException("expected exactly one datum, found " + parsed.size());
        return parsed.get(0).toValue(false);
    }
    private Datum read(int depth) {
        if (depth > maxDepth) throw error("restriction","Datum nesting limit exceeded");
        skipSpace(depth);
        int start=bytes, row=line, col=column;
        if (end()) throw incomplete("Expected datum");
        int cp=take(); Object value;
        if (cp=='(' || cp=='[') value=readSequence(cp=='('?')':']',depth,true);
        else if(cp==')'||cp==']') throw error("reader","Unexpected closing bracket");
        else if(cp=='\''||cp=='`'||cp==',') {
            String keyword=cp=='\''?"quote":cp=='`'?"quasiquote":"unquote";
            if(cp==','&&!end()&&peek()=='@'){take();keyword="unquote-splicing";}
            value=abbreviation(keyword,depth,start,row,col);
        } else if(cp=='"') value=readString();
        else if(cp=='#'&&!end()&&peek()=='\\') {take();value=readCharacter();}
        else if(cp=='#'&&!end()&&peek()=='(') {
            take();Datum.Form form=readSequence(')',depth,false);
            value=new Datum.Vector(form.elements);
        } else if(cp=='#'&&startsWith("vu8(")) {
            for(int i=0;i<4;i++)take();Datum.Form form=readSequence(')',depth,false);
            byte[] data=new byte[form.elements.size()];
            for(int i=0;i<data.length;i++){
                Object n=form.elements.get(i).value;
                BigInteger integer=n instanceof BigInteger?(BigInteger)n:n instanceof Value.Int?((Value.Int)n).value:null;
                if(integer==null||integer.signum()<0||integer.compareTo(BigInteger.valueOf(255))>0)
                    throw error("reader","Bytevector literal requires exact octets");
                data[i]=integer.byteValue();
            }value=new Value.Bytes(data,false);
        } else if(cp=='#'&&!end()&&(peek()=='\''||peek()=='`'||peek()==',')) {
            int ch=take();String keyword=ch=='\''?"syntax":ch=='`'?"quasisyntax":"unsyntax";
            if(ch==','&&!end()&&peek()=='@'){take();keyword="unsyntax-splicing";}
            value=abbreviation(keyword,depth,start,row,col);
        } else {
            String token=token(cp);
            if(token.equalsIgnoreCase("#t"))value=Boolean.TRUE;
            else if(token.equalsIgnoreCase("#f"))value=Boolean.FALSE;
            else {
                Value numeric=parseNumber(token);
                if(numeric!=null) value=numeric instanceof Value.Int?((Value.Int)numeric).value:numeric;
                else value=new Datum.Symbol(identifier(token));
            }
        }
        return new Datum(value,span(start,bytes,row,col));
    }
    private Datum.Form abbreviation(String keyword,int depth,int start,int row,int col){
        Datum inner=read(depth+1);
        return new Datum.Form(List.of(new Datum(new Datum.Symbol(keyword),span(start,bytes,row,col)),inner));
    }
    private Datum.Form readSequence(int close,int depth,boolean allowDottedTail){
        List<Datum> items=new ArrayList<>();Datum tail=null;skipSpace(depth+1);
        while(!end()&&peek()!=close){
            if(peek()==')'||peek()==']')throw error("reader","Mismatched brackets");
            if(peek()=='.'&&(input.peek(1)<0||delimiter(input.peek(1)))){
                if(!allowDottedTail)throw error("reader","Dot is not allowed in a vector or bytevector");
                take();if(items.isEmpty())throw error("reader","Dot requires preceding element");
                tail=read(depth+1);skipSpace(depth+1);
                if(end())throw incomplete("Expected closing bracket after dotted tail");
                if(peek()!=close)throw error("reader","Expected closing bracket after dotted tail");
                break;
            }
            items.add(read(depth+1));skipSpace(depth+1);
        }
        if(end())throw incomplete("Unclosed list");take();return new Datum.Form(items,tail);
    }
    static final int MAX_NUMERIC_TOKEN = 1_048_576;
    static boolean oversizedToken(CharSequence spelling) {
        if (spelling.length() <= 65_536) return false;
        char first = spelling.charAt(0);
        boolean numeric = first >= '0' && first <= '9' || first == '#' || first == '.'
            || ((first == '+' || first == '-') && spelling.charAt(1) != '>');
        return !numeric || spelling.length() > MAX_NUMERIC_TOKEN;
    }
    private String token(int first){
        return token(first,true);
    }
    private String token(int first,boolean escapes){
        StringBuilder out=new StringBuilder().appendCodePoint(first);
        if(first=='\\'&&escapes)identifierEscape(out);
        boolean numericPrefix=first=='#';
        while(!end()&&(!delimiter(peek())||peek()=='#'&&numericPrefix&&(out.length()&1)==0)){
            int cp=take();out.appendCodePoint(cp);
            numericPrefix &= (out.length()&1)==0 ? "eEiIbBoOdDxX".indexOf(cp)>=0 : cp=='#';
            if(cp=='\\'&&escapes)identifierEscape(out);
            if(oversizedToken(out))throw error("restriction","Token exceeds length limit");
        }
        return out.toString();
    }
    private void identifierEscape(StringBuilder out){
        if(end())throw incomplete("Expected inline identifier hex escape");
        if(peek()!='x')throw error("reader","Expected inline identifier hex escape");
        out.appendCodePoint(take());
        readInlineScalar(out);
    }
    private String identifier(String raw){
        if(raw.equals("+")||raw.equals("-")||raw.equals("..."))return raw;
        StringBuilder out=new StringBuilder();int pos=0, index=0;boolean arrow=raw.startsWith("->");
        while(pos<raw.length()){
            int cp=raw.codePointAt(pos);boolean escaped=false;pos+=Character.charCount(cp);
            if(cp=='\\'){
                if(pos>=raw.length()||raw.charAt(pos++)!='x')throw error("reader","Invalid identifier escape");
                int end=raw.indexOf(';',pos);if(end<0)throw error("reader","Unclosed identifier escape");
                cp=scalar(raw,pos,end);pos=end+1;escaped=true;
            }
            if(!escaped&&!(index==0?initial(cp)||arrow:subsequent(cp)))throw error("reader","Invalid R6RS identifier: "+raw);
            out.appendCodePoint(cp);index++;
        }
        if(index==0)throw error("reader","Empty identifier");return out.toString();
    }
    static boolean initial(int cp){
        if(cp<128)return cp>='a'&&cp<='z'||cp>='A'&&cp<='Z'||"!$%&*/:<=>?^_~".indexOf(cp)>=0;
        int t=UCharacter.getType(cp);
        return t==UCharacterCategory.UPPERCASE_LETTER||t==UCharacterCategory.LOWERCASE_LETTER||t==UCharacterCategory.TITLECASE_LETTER
            ||t==UCharacterCategory.MODIFIER_LETTER||t==UCharacterCategory.OTHER_LETTER||t==UCharacterCategory.NON_SPACING_MARK
            ||t==UCharacterCategory.LETTER_NUMBER||t==UCharacterCategory.OTHER_NUMBER||t==UCharacterCategory.DASH_PUNCTUATION
            ||t==UCharacterCategory.CONNECTOR_PUNCTUATION||t==UCharacterCategory.OTHER_PUNCTUATION||t==UCharacterCategory.CURRENCY_SYMBOL
            ||t==UCharacterCategory.MATH_SYMBOL||t==UCharacterCategory.MODIFIER_SYMBOL||t==UCharacterCategory.OTHER_SYMBOL||t==UCharacterCategory.PRIVATE_USE;
    }
    static boolean subsequent(int cp){
        int t=UCharacter.getType(cp);return initial(cp)||cp>='0'&&cp<='9'||"+-.@".indexOf(cp)>=0
            ||t==UCharacterCategory.DECIMAL_DIGIT_NUMBER||t==UCharacterCategory.COMBINING_SPACING_MARK||t==UCharacterCategory.ENCLOSING_MARK;
    }
    private Value.Chr readCharacter(){
        if(end())throw incomplete("Missing character");int cp=take();
        String token=delimiter(cp)?new String(Character.toChars(cp)):token(cp,false);
        if(!end()&&!delimiter(peek()))throw error("reader","Character must be delimited");
        Integer named=CHARACTERS.get(token);
        if(named!=null)return new Value.Chr(named);
        if(token.codePointCount(0,token.length())==1)return new Value.Chr(token.codePointAt(0));
        if(token.startsWith("x"))return new Value.Chr(scalar(token,1,token.length()));
        throw error("reader","Unknown character name");
    }
    private Value.Str readString(){
        StringBuilder out=new StringBuilder();boolean closed=false;
        while(!end()){
            int cp=take();if(cp=='"'){closed=true;break;}
            if(cp=='\\'){
                if(end())throw incomplete("Unclosed string escape");cp=take();
                if(intraline(cp)||lineEnding(cp)){
                    while(intraline(cp)&&!end())cp=take();
                    if(!lineEnding(cp))throw error("reader","Expected continuation line ending");
                    if(cp=='\r'&&!end()&&(peek()=='\n'||peek()==0x85))take();
                    while(!end()&&intraline(peek()))take();continue;
                }
                cp = cp == 'x' ? readInlineScalar(null) : simpleStringEscape(cp);
                if (cp < 0) throw error("reader","Unknown string escape");
            } else if(lineEnding(cp)){
                if(cp=='\r'&&!end()&&(peek()=='\n'||peek()==0x85))take();cp='\n';
            }
            out.appendCodePoint(cp);
        }
        if(!closed)throw incomplete("Unclosed string");return new Value.Str(out.toString(),false);
    }
    static final class HexScalar {
        private int value;
        private boolean hasDigit;
        boolean append(int cp) {
            int digit;
            if (cp >= '0' && cp <= '9') digit = cp - '0';
            else if (cp >= 'A' && cp <= 'F') digit = cp - 'A' + 10;
            else if (cp >= 'a' && cp <= 'f') digit = cp - 'a' + 10;
            else return false;
            value = value * 16 + digit;
            hasDigit = true;
            return value <= Character.MAX_CODE_POINT;
        }
        boolean complete() {
            return hasDigit && (value < Character.MIN_SURROGATE || value > Character.MAX_SURROGATE);
        }
    }
    private int readInlineScalar(StringBuilder spelling) {
        HexScalar scalar = new HexScalar();
        while (!end()) {
            int cp = take();
            if (spelling != null) {
                spelling.appendCodePoint(cp);
                if (spelling.length() > 65536) throw error("restriction","Token exceeds length limit");
            }
            if (cp == ';') {
                if (!scalar.complete()) throw error("reader","Invalid Unicode scalar");
                return scalar.value;
            }
            if (!scalar.append(cp)) throw error("reader","Invalid Unicode escape");
        }
        throw incomplete("Unclosed inline hex escape");
    }
    private int scalar(String text, int start, int end) {
        HexScalar scalar = new HexScalar();
        for (int i=start; i<end; i++)
            if (!scalar.append(text.charAt(i))) throw error("reader","Invalid Unicode escape");
        if (!scalar.complete()) throw error("reader","Invalid Unicode scalar");
        return scalar.value;
    }
    private Value parseNumber(String raw){
        return NumberSyntax.parse(raw,10,span(bytes,bytes,line,column));
    }
    private void skipSpace(int depth){
        if(depth>MAX_DEPTH)throw error("restriction","Comment nesting limit exceeded");
        while(!end()){
            if(space(peek())){take();continue;}
            if(peek()==';'){while(!end()&&!lineEnding(peek())&&peek()!=0x2029)take();continue;}
            if(startsWith("#;")){take();take();read(depth+1);continue;}
            if(startsWith("#!r6rs")){
                for(int i=0;i<6;i++)take();continue;
            }
            if(startsWith("#|")){
                take();take();int nesting=1;
                while(nesting>0){
                    if(end())throw incomplete("Unclosed block comment");
                    if(startsWith("#|")){take();take();if(++nesting>MAX_DEPTH)throw error("restriction","Block comment depth limit");}
                    else if(startsWith("|#")){take();take();nesting--;}
                    else take();
                }continue;
            }return;
        }
    }
    static int simpleStringEscape(int cp) {
        switch (cp) {
            case 'a': return 7;
            case 'b': return 8;
            case 't': return 9;
            case 'n': return 10;
            case 'v': return 11;
            case 'f': return 12;
            case 'r': return 13;
            case '"': case '\\': return cp;
            default: return -1;
        }
    }
    static boolean intraline(int cp){return cp=='\t'||UCharacter.getType(cp)==UCharacterCategory.SPACE_SEPARATOR;}
    static boolean lineEnding(int cp){return cp=='\n'||cp=='\r'||cp==0x85||cp==0x2028;}
    static boolean space(int cp){return UCharacter.hasBinaryProperty(cp,UProperty.WHITE_SPACE);}
    static boolean delimiter(int cp){return space(cp)||"()[]\";#".indexOf(cp)>=0;}
    private boolean startsWith(String prefix) {
        for (int i=0;i<prefix.length();i++) if (input.peek(i)!=prefix.charAt(i)) return false;
        return true;
    }
    private boolean end(){return input.peek(0)<0;}
    private int peek(){return input.peek(0);}
    private int take() {
        checkCancelled();
        int cp = input.take();
        advancePosition(cp);
        return cp;
    }
    private void advancePosition(int cp) {
        int next = bytes + utf8Width(cp);
        if (next > MAX_SOURCE_BYTES) throw error("restriction", "Source exceeds byte limit");
        bytes = next;
        if (lineEnding(cp)) {
            if (!(previous == '\r' && (cp == '\n' || cp == 0x85))) line++;
            column = 1;
        } else {
            column++;
        }
        previous = cp;
    }
    private static int utf8Width(int cp){return cp<0x80?1:cp<0x800?2:cp<0x10000?3:4;}
    private Source.Span span(int start,int end,int row,int col) {
        return identity==null ? new Source.Span(name,start,end,row,col) : new Source.Span(identity,start,end,row,col);
    }
    private Source.Error error(String code,String message){return new Source.Error(code,message,span(bytes,bytes,line,column));}
    private Source.Error incomplete(String message){return new Source.Error("reader",message,span(bytes,bytes,line,column),null,true);}
    private void checkCancelled() {
        if(cancelled.get())throw error("cancelled","Reading cancelled");
        ResourceBudget.work(1);
    }
}
