package parrot.lang.scheme;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** Trampolined native work whose Scheme callbacks use the current VM context. */
final class NativeSteps {
    interface Body { Step apply(List<Value> args,Source.Span span); }
    static final class Procedure extends Value.Procedure {
        final int min,max;
        final Body body;
        Procedure(int min,int max,Body body) { this.min=min; this.max=max; this.body=body; }
        Step call(List<Value> args,Source.Span span) {
            if(args.size()<min||args.size()>max)throw new Source.Error("arity","Primitive argument count mismatch",span);
            return body.apply(args,span);
        }
    }
    static final class Step {
        final List<Value> result,args;
        final Value.Procedure callback;
        final Function<List<Value>,Step> resume;
        final Supplier<Step> next;
        private Step(List<Value> result,Value.Procedure callback,List<Value> args,Function<List<Value>,Step> resume,Supplier<Step> next) {
            this.result=result; this.callback=callback; this.args=args; this.resume=resume; this.next=next;
        }
        Step then(Function<Value,Step> continuation) {
            if(result!=null)return defer(()->continuation.apply(single(result)));
            if(next!=null)return defer(()->next.get().then(continuation));
            return call(callback,args,values->resume.apply(values).then(continuation));
        }
    }
    private NativeSteps() {}
    static Step done(Value value) { return new Step(List.of(value),null,null,null,null); }
    static Step defer(Supplier<Step> next) { return new Step(null,null,null,null,next); }
    static Step call(Value.Procedure callback,List<Value> args,Function<List<Value>,Step> resume) {
        return new Step(null,callback,List.copyOf(args),resume,null);
    }
    static Value single(List<Value> values) {
        if(values.size()!=1)throw new IllegalArgumentException("Callback must return exactly one value");
        return values.get(0);
    }
    static Procedure scheduled(Step step) { return new Procedure(0,0,(a,s)->step.next==null ? step : step.next.get()); }
}
