package parrot.lang.scheme;

import java.util.Objects;
import java.util.Optional;

/** Half-open UTF-8 byte range, with one-based line and scalar column. */
public final class Source {
    private Source() {}

    public static final class Identity {
        public final String name;
        public final String sha256;
        public final int utf8Bytes;
        private final String content;
        private Identity(String name,String sha256,int utf8Bytes,String content) {
            this.name=name; this.sha256=sha256; this.utf8Bytes=utf8Bytes; this.content=content;
        }
        public static Identity text(String name,String text) {
            Objects.requireNonNull(name); Objects.requireNonNull(text);
            ResourceBudget.work(text.length());
            long utf8=0;
            for(int offset=0;offset<text.length();) {
                char ch=text.charAt(offset);
                if(Character.isSurrogate(ch) && !(Character.isHighSurrogate(ch) && offset+1<text.length()
                        && Character.isLowSurrogate(text.charAt(offset+1))))
                    throw new IllegalArgumentException("Source contains an unpaired Unicode surrogate");
                int cp=text.codePointAt(offset); utf8+=cp<0x80?1:cp<0x800?2:cp<0x10000?3:4;
                if(utf8>Integer.MAX_VALUE)throw new IllegalArgumentException("Source is too large");
                offset+=Character.charCount(cp);
            }
            ResourceBudget.source((int)utf8,text.length(),name.length());
            byte[] bytes=text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try {
                byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
                StringBuilder hash=new StringBuilder(64);
                for(byte octet:digest) { hash.append(Character.forDigit((octet&255)>>>4,16)); hash.append(Character.forDigit(octet&15,16)); }
                return new Identity(name,hash.toString(),bytes.length,text);
            } catch(java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException("SHA-256 is required",unavailable); }
        }
        public String content() { return content; }
        public String slice(Span span) {
            if(span.source.isEmpty() || !equals(span.source.get()))
                throw new IllegalArgumentException("Span belongs to another source revision");
            if(span.startByte<0 || span.endByte<span.startByte || span.endByte>utf8Bytes)
                throw new IllegalArgumentException("Source byte range is out of bounds");
            return content.substring(utf16Offset(span.startByte),utf16Offset(span.endByte));
        }
        private int utf16Offset(int target) {
            int offset=0,bytes=0;
            while(bytes<target && offset<content.length()) {
                int cp=content.codePointAt(offset);
                bytes+=cp<0x80 ? 1 : cp<0x800 ? 2 : cp<0x10000 ? 3 : 4;
                offset+=Character.charCount(cp);
            }
            if(bytes!=target)throw new IllegalArgumentException("Source byte range splits a Unicode scalar");
            return offset;
        }
        public Optional<String> line(int number) {
            if(number<1)throw new IllegalArgumentException("Source line must be positive");
            int row=1,start=0,offset=0;
            while(offset<content.length()) {
                int cp=content.codePointAt(offset);
                if(Reader.lineEnding(cp)) {
                    if(row==number)return Optional.of(content.substring(start,offset));
                    offset+=Character.charCount(cp);
                    if(cp=='\r' && offset<content.length()
                            && (content.charAt(offset)=='\n' || content.charAt(offset)==0x85))offset++;
                    row++; start=offset;
                } else offset+=Character.charCount(cp);
            }
            return row==number ? Optional.of(content.substring(start)) : Optional.empty();
        }
        @Override public boolean equals(Object other) {
            return other instanceof Identity && name.equals(((Identity)other).name) && sha256.equals(((Identity)other).sha256);
        }
        @Override public int hashCode() { return Objects.hash(name,sha256); }
        @Override public String toString() { return name+"@sha256:"+sha256; }
    }

    public static final class Expansion {
        public final String keyword;
        public final Span invocation;
        public final Span definition;
        Expansion(String keyword,Span invocation,Span definition) {
            ResourceBudget.allocate(48);
            this.keyword=Objects.requireNonNull(keyword);
            this.invocation=Objects.requireNonNull(invocation);
            this.definition=Objects.requireNonNull(definition);
        }
    }

    /** Most recent application first, including retained syntax and generated definitions. */
    public static java.util.List<Expansion> expansionTrace(Span span,int limit) {
        if(limit<1 || limit>4096)throw new IllegalArgumentException("Expansion trace limit must be between 1 and 4096");
        java.util.Deque<Span> pending=new java.util.ArrayDeque<>(); pending.push(Objects.requireNonNull(span));
        java.util.Set<Span> positions=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.Set<Expansion> seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.List<Expansion> result=new java.util.ArrayList<>();
        while(!pending.isEmpty() && result.size()<limit) {
            Span position=pending.pop();
            if(!positions.add(position))continue;
            position.origin.ifPresent(pending::push);
            position.expansion.ifPresent(event->{
                if(seen.add(event)) {
                    result.add(event); pending.push(event.definition); pending.push(event.invocation);
                }
            });
        }
        return java.util.List.copyOf(result);
    }

    public static final class Span {
        public final String name;
        public final int startByte;
        public final int endByte;
        public final int line;
        public final int column;
        public final Optional<Identity> source;
        public final Optional<Expansion> expansion;
        public final Optional<Span> origin;

        public Span(String name, int startByte, int endByte, int line, int column) {
            this(name,null,startByte,endByte,line,column);
        }
        public Span(Identity source,int startByte,int endByte,int line,int column) {
            this(Objects.requireNonNull(source).name,source,startByte,endByte,line,column);
        }
        private Span(String name,Identity source,int startByte,int endByte,int line,int column) {
            ResourceBudget.allocate(80);
            this.name = Objects.requireNonNull(name);
            this.source = Optional.ofNullable(source);
            this.startByte = startByte;
            this.endByte = endByte;
            this.line = line;
            this.column = column;
            this.expansion=Optional.empty(); this.origin=Optional.empty();
        }

        private Span(Span original,Expansion event) {
            ResourceBudget.allocate(80);
            name=original.name; source=original.source;
            startByte=original.startByte; endByte=original.endByte; line=original.line; column=original.column;
            expansion=Optional.of(event); origin=Optional.of(original);
        }
        Span expanded(Expansion event) { return new Span(this,event); }

        public Optional<String> text() { return source.map(identity->identity.slice(this)); }

        @Override public String toString() {
            return name + ":" + line + ":" + column;
        }
    }

    /** Retained Scheme calls, innermost first; no environments, arguments or VM frames. */
    public static final class CallFrame {
        public final String procedure;
        public final Span span;
        CallFrame(String procedure,Span span) {
            this.procedure=Objects.requireNonNull(procedure);
            this.span=Objects.requireNonNull(span);
        }
    }

    public static final class CallTrace {
        public static final int LIMIT=64;
        private static final CallTrace EMPTY=new CallTrace(java.util.List.of(),false);
        public final java.util.List<CallFrame> frames;
        public final boolean truncated;
        CallTrace(java.util.List<CallFrame> frames,boolean truncated) {
            if(frames.size()>LIMIT)throw new IllegalArgumentException("Call trace exceeds limit");
            this.frames=java.util.List.copyOf(frames); this.truncated=truncated;
        }
    }

    public static final class Error extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final String code;
        public final Span span;
        public final java.util.Optional<Value> raised;
        public final boolean incomplete;
        public final String detail;
        private volatile CallTrace calls=CallTrace.EMPTY;

        public CallTrace callTrace() { return calls; }
        synchronized void attachCallTrace(CallTrace trace) {
            if(calls==CallTrace.EMPTY)calls=Objects.requireNonNull(trace);
        }

        public Error(String code, String message, Span span) {
            this(code, message, span, null);
        }
        public Error(String code, String message, Span span, Value raised) {
            this(code, message, span, raised, false);
        }
        Error(String code, String message, Span span, Value raised, boolean incomplete) {
            super(span + " [" + code + "] " + message);
            this.code = code;
            this.detail = message;
            this.span = span;
            this.raised = java.util.Optional.ofNullable(raised);
            this.incomplete = incomplete;
        }
        Error expanded(Expansion event) {
            try(ResourceBudget.Scope ignored=ResourceBudget.suspend()) { return expandedUnmetered(event); }
        }
        private Error expandedUnmetered(Expansion event) {
            Error next=new Error(code,detail,span.expanded(event),raised.orElse(null),incomplete);
            next.calls=calls;
            next.initCause(this);
            return next;
        }
    }
}
