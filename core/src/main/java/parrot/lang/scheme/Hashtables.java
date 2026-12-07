package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Storage never calls Scheme; hashing and equivalence callbacks run in the VM. */
final class Hashtables {
    private static final int MAX_ENTRIES = 65536;
    static final class Table extends Value {
        final Value.Procedure hash, equivalence;
        final boolean internalHash, mutable;
        Map<BigInteger,List<Entry>> buckets;
        BigInteger revision = BigInteger.ZERO;
        int size;
        Table(Value.Procedure hash,Value.Procedure equivalence,boolean internalHash,boolean mutable,
              Map<BigInteger,List<Entry>> buckets) {
            this.hash = hash; this.equivalence = equivalence; this.internalHash = internalHash; this.mutable = mutable;
            this.buckets = buckets;
        }
        void changed() { revision = revision.add(BigInteger.ONE); }
    }
    private static final class Entry extends Value {
        final Table owner;
        final Value key;
        Value value;
        Entry(Table owner,Value key,Value value) { this.owner = owner; this.key = key; this.value = value; }
    }
    private Hashtables() {}
    static List<Value> debugEntries(Table table,int maximum) {
        List<Value> values=new ArrayList<>();
        for(List<Entry> bucket:table.buckets.values())for(Entry entry:bucket) {
            if(values.size()>=maximum*2)return List.copyOf(values);
            values.add(entry.key); values.add(entry.value);
        }
        return List.copyOf(values);
    }
    static void install(Map<String,Value.Procedure> b) {
        for (boolean eqv : List.of(false,true)) {
            Value.Procedure equality = b.get(eqv ? "eqv?" : "eq?");
            Value.Procedure hash = new Primitives.Native(1,1,(a,s) -> unsigned(identityHash(a.get(0),eqv)));
            b.put(eqv ? "make-eqv-hashtable" : "make-eq-hashtable",new Primitives.Native(0,1,(a,s) -> {
                return new Table(hash,equality,true,true,newBuckets(a,0,s));
            }));
        }
        b.put("make-hashtable",new Primitives.Native(2,3,(a,s) -> {
            return new Table(Primitives.procedure(a.get(0),s),Primitives.procedure(a.get(1),s),false,true,newBuckets(a,2,s));
        }));
        put(b,"hashtable?",1,(a,s) -> Value.bool(a.get(0) instanceof Table));
        put(b,"hashtable-size",1,(a,s) -> new Value.Int(table(a.get(0),s).size));
        put(b,"hashtable-mutable?",1,(a,s) -> Value.bool(table(a.get(0),s).mutable));
        put(b,"hashtable-equivalence-function",1,(a,s) -> table(a.get(0),s).equivalence);
        put(b,"hashtable-hash-function",1,(a,s) -> { Table table = table(a.get(0),s); return table.internalHash ? Value.FALSE : table.hash; });
        b.put("hashtable-copy",new Primitives.Native(1,2,(a,s) -> {
            Table original = table(a.get(0),s), copy = new Table(original.hash,original.equivalence,original.internalHash,a.size()==2 && a.get(1)!=Value.FALSE,new LinkedHashMap<>());
            original.buckets.forEach((hash,entries) -> {
                List<Entry> next = new ArrayList<>();
                for (Entry entry : entries) { RuntimeChecks.check(); next.add(new Entry(copy,entry.key,entry.value)); } copy.buckets.put(hash,next);
            });
            copy.size = original.size; return copy;
        }));
        b.put("hashtable-clear!",new Primitives.Native(1,2,(a,s) -> {
            Table table = writable(a.get(0),s);
            if (a.size() == 2) table.buckets = newBuckets(a,1,s);
            else table.buckets.clear();
            table.size = 0; table.changed(); return Value.UNSPECIFIED;
        }));
        put(b,"hashtable-keys",1,(a,s) -> entries(table(a.get(0),s)).get(0));
        b.put("hashtable-entries",new Primitives.Multiple(1,(a,s) -> entries(table(a.get(0),s))));
        put(b,"%table-info",1,(a,s) -> {
            Table table = table(a.get(0),s); return new Value.Vec(List.of(table.hash,table.equivalence,new Value.Int(table.revision)),false);
        });
        put(b,"%table-check-version",2,(a,s) -> { version(table(a.get(0),s),a.get(1),s); return Value.UNSPECIFIED; });
        put(b,"%table-check-mutable",1,(a,s) -> { writable(a.get(0),s); return Value.UNSPECIFIED; });
        put(b,"%table-bucket",2,(a,s) -> {
            Table table = table(a.get(0),s); return Value.list(table.buckets.getOrDefault(hash(a.get(1),s),List.of()),false);
        });
        put(b,"%table-entry-key",1,(a,s) -> entry(a.get(0),s).key);
        put(b,"%table-entry-value",1,(a,s) -> entry(a.get(0),s).value);
        put(b,"%table-put",6,(a,s) -> {
            Table table = writable(a.get(0),s); BigInteger hash = hash(a.get(3),s); version(table,a.get(4),s);
            Entry entry = a.get(5)==Value.FALSE ? null : entry(a.get(5),s);
            if (entry == null) {
                if (table.size >= MAX_ENTRIES) throw new Source.Error("restriction","Hashtable entry limit exceeded",s);
                table.buckets.computeIfAbsent(hash,unused -> new ArrayList<>()).add(new Entry(table,a.get(1),a.get(2))); table.size++;
            } else {
                if (entry.owner != table) throw assertion("Hashtable entry owner mismatch",s); entry.value = a.get(2);
            }
            table.changed(); return Value.UNSPECIFIED;
        });
        put(b,"%table-delete",4,(a,s) -> {
            Table table = writable(a.get(0),s); BigInteger hash = hash(a.get(1),s); version(table,a.get(2),s);
            if (a.get(3) != Value.FALSE) {
                Entry entry = entry(a.get(3),s); List<Entry> bucket = table.buckets.get(hash);
                if (entry.owner != table || bucket == null || !bucket.remove(entry)) throw assertion("Hashtable entry owner mismatch",s);
                if (bucket.isEmpty()) table.buckets.remove(hash); table.size--; table.changed();
            }
            return Value.UNSPECIFIED;
        });
        put(b,"equal-hash",1,(a,s) -> unsigned(new StructuralHash().hash(a.get(0),32)));
        put(b,"string-hash",1,(a,s) -> {
            if (!(a.get(0) instanceof Value.Str)) throw assertion("Expected string",s); return unsigned(((Value.Str)a.get(0)).text().hashCode());
        });
        put(b,"string-ci-hash",1,(a,s) -> unsigned(UnicodeLibrary.fold(UnicodeLibrary.string(a.get(0),s)).hashCode()));
        put(b,"symbol-hash",1,(a,s) -> {
            if (!(a.get(0) instanceof Value.Sym)) throw assertion("Expected symbol",s); return unsigned(((Value.Sym)a.get(0)).name.hashCode());
        });
    }
    private static List<Value> entries(Table table) {
        List<Value> keys = new ArrayList<>(), values = new ArrayList<>();
        for (List<Entry> bucket : table.buckets.values()) for (Entry entry : bucket) { RuntimeChecks.check(); keys.add(entry.key); values.add(entry.value); }
        return List.of(new Value.Vec(keys,true),new Value.Vec(values,true));
    }
    private static int identityHash(Value value,boolean eqv) {
        if (eqv && value instanceof Value.Cpx) return 31*identityHash(((Value.Cpx)value).real,true)+identityHash(((Value.Cpx)value).imaginary,true);
        if (value instanceof Value.Sym) return ((Value.Sym)value).name.hashCode();
        if (value instanceof Value.Chr) return ((Value.Chr)value).scalar;
        if (eqv && Primitives.exact(value)) return 31*Primitives.numerator(value).hashCode()+Primitives.denominator(value).hashCode();
        if (eqv && value instanceof Value.Real) return Long.hashCode(Double.doubleToRawLongBits(((Value.Real)value).value));
        return System.identityHashCode(value);
    }
    private static final class StructuralHash {
        // The prefix of the unfolded value is determined only by its contents. Counting
        // object identities here would distinguish a shared subgraph from an equal copy.
        private int remaining = 4096;

        int hash(Value value, int depth) {
            RuntimeChecks.check();
            if (remaining == 0) return 1;
            remaining--;
            if (depth == 0) return 1;
            if (value instanceof Value.Pair) {
                Value.Pair pair = (Value.Pair) value;
                return 31 * hash(pair.car(), depth - 1) + hash(pair.cdr(), depth - 1) + 7;
            }
            if (value instanceof Value.Vec) {
                Value.Vec vector = (Value.Vec) value;
                int count = Math.min(vector.length(), remaining);
                int result = vector.length();
                for (int i = 0; i < count && remaining > 0; i++) {
                    int index = sampleIndex(i, count, vector.length());
                    result = 31 * result + hash(vector.ref(index), depth - 1);
                }
                return result;
            }
            if (value instanceof Value.Bytes) {
                Value.Bytes bytes = (Value.Bytes) value;
                int count = Math.min(bytes.length(), remaining);
                remaining -= count;
                int result = bytes.length();
                for (int i = 0; i < count; i++) {
                    result = 31 * result + bytes.ref(sampleIndex(i, count, bytes.length()));
                }
                return result;
            }
            if (value instanceof Value.Str) {
                Value.Str string = (Value.Str) value;
                int count = Math.min(string.length(), remaining);
                remaining -= count;
                int result = 0;
                for (int i = 0; i < count; i++) {
                    int cp = string.ref(sampleIndex(i, count, string.length()));
                    if (Character.isSupplementaryCodePoint(cp)) {
                        result = 31 * result + Character.highSurrogate(cp);
                        result = 31 * result + Character.lowSurrogate(cp);
                    } else {
                        result = 31 * result + cp;
                    }
                }
                return result;
            }
            return identityHash(value, true);
        }

        // For a wide leaf or vector, distribute the visits from the first element to the last.
        private static int sampleIndex(int position, int count, int length) {
            if (count == length || count <= 1) return position;
            return (int) ((long) position * (length - 1) / (count - 1));
        }
    }
    private static Value.Int unsigned(int hash) { return new Value.Int(Integer.toUnsignedLong(hash)); }
    private static BigInteger hash(Value value,Source.Span span) {
        BigInteger hash = Primitives.integer(value,span); if (hash.signum()<0) throw assertion("Hash function must return a nonnegative exact integer",span); return hash;
    }
    private static void version(Table table,Value revision,Source.Span span) {
        if (!table.revision.equals(Primitives.integer(revision,span))) throw assertion("Hashtable changed during callback or continuation reentry",span);
    }
    private static Map<BigInteger,List<Entry>> newBuckets(List<Value> args, int index, Source.Span span) {
        if (args.size() <= index) return new LinkedHashMap<>();
        BigInteger hint = Primitives.integer(args.get(index),span);
        if (hint.signum() < 0) throw new Source.Error("range","Expected nonnegative hashtable capacity",span);
        int count = hint.min(BigInteger.valueOf(MAX_ENTRIES)).intValue();
        // LinkedHashMap allocates a power-of-two bucket array on first insertion.
        int buckets = count <= 1 ? 1 : Integer.highestOneBit(count - 1) << 1;
        ResourceBudget.array(buckets,8);
        return new LinkedHashMap<>(buckets,1.0f);
    }
    private static Table table(Value value,Source.Span span) {
        if (!(value instanceof Table)) throw assertion("Expected hashtable",span); return (Table)value;
    }
    private static Table writable(Value value,Source.Span span) {
        Table table = table(value,span); if (!table.mutable) throw assertion("Cannot modify immutable hashtable",span); return table;
    }
    private static Entry entry(Value value,Source.Span span) {
        if (!(value instanceof Entry)) throw assertion("Invalid internal hashtable entry",span); return (Entry)value;
    }
    private static Source.Error assertion(String text,Source.Span span) { return new Source.Error("assertion",text,span); }
    private static void put(Map<String,Value.Procedure> b,String name,int count,Primitives.Body body) { b.put(name,new Primitives.Native(count,count,body)); }
}
