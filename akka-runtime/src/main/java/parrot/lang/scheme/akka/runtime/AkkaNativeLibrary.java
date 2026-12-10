package parrot.lang.scheme.akka.runtime;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.Value;
import parrot.lang.scheme.akka.ActorHandle;
import parrot.lang.scheme.akka.SchemeMessage;

/** Conversions for plain Akka message values that do not require an actor runtime. */
public final class AkkaNativeLibrary {
    private AkkaNativeLibrary() {}

    public static NativeLibrary create() {
        Map<String, NativeLibrary.Function> functions = new LinkedHashMap<>();
        functions.put("message", new NativeLibrary.Function(2, 2, (arguments, source) -> {
            if (!(arguments.get(0) instanceof Value.Str))
                throw new IllegalArgumentException("message type key must be a string");
            if (!(arguments.get(1) instanceof Value.Bytes))
                throw new IllegalArgumentException("message payload must be a bytevector");
            return List.of(CapabilityRegistry.MESSAGE.wrap(
                    SchemeValueBridge.messageFrom(Value.list(arguments, false))));
        }));
        functions.put("message-type-key", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(new Value.Str(message(arguments.get(0)).typeKey(), false))));
        functions.put("message-payload", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(new Value.Bytes(message(arguments.get(0)).payload(), false))));
        functions.put("actor-path", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(new Value.Str(actor(arguments.get(0)).path(), false))));
        functions.put("actor-local?", new NativeLibrary.Function(1, 1, (arguments, source) ->
                List.of(Value.bool(actor(arguments.get(0)) instanceof parrot.lang.scheme.akka.LocalActorHandle))));
        return new NativeLibrary("parrot akka values", List.of(BigInteger.ONE), functions);
    }

    private static SchemeMessage message(Value value) {
        if (!CapabilityRegistry.MESSAGE.accepts(value))
            throw new IllegalArgumentException("expected akka message");
        return CapabilityRegistry.MESSAGE.unwrap(value);
    }

    private static ActorHandle actor(Value value) {
        if (!CapabilityRegistry.ACTOR.accepts(value))
            throw new IllegalArgumentException("expected actor handle");
        return CapabilityRegistry.ACTOR.unwrap(value);
    }
}
