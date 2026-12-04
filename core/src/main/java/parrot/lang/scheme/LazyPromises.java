package parrot.lang.scheme;

import java.util.Map;

/** Lazy memoized evaluation; unrelated to a host asynchronous operation. */
final class LazyPromises {
    static final class Promise extends Value {
        Value.Procedure thunk;
        Value result;
        boolean ready;
        Promise(Value.Procedure thunk) { this.thunk = thunk; }
    }
    private LazyPromises() {}
    static void install(Map<String,Value.Procedure> b) {
        b.put("%make-promise",new Primitives.Native(1,1,(a,s) -> new Promise(Primitives.procedure(a.get(0),s))));
        b.put("%promise-ready?",new Primitives.Native(1,1,(a,s) -> Value.bool(promise(a.get(0),s).ready)));
        b.put("%promise-thunk",new Primitives.Native(1,1,(a,s) -> {
            Promise promise = promise(a.get(0),s);
            if (promise.ready) throw new Source.Error("assertion","Promise has already been forced",s);
            return promise.thunk;
        }));
        b.put("%promise-value",new Primitives.Native(1,1,(a,s) -> {
            Promise promise = promise(a.get(0),s);
            if (!promise.ready) throw new Source.Error("assertion","Promise is not ready",s); return promise.result;
        }));
        b.put("%promise-store",new Primitives.Native(2,2,(a,s) -> {
            Promise promise = promise(a.get(0),s);
            if (!promise.ready) { promise.result = a.get(1); promise.ready = true; promise.thunk = null; }
            return promise.result;
        }));
    }
    private static Promise promise(Value value,Source.Span span) {
        if (!(value instanceof Promise)) throw new Source.Error("assertion","Expected lazy promise",span); return (Promise)value;
    }
}
