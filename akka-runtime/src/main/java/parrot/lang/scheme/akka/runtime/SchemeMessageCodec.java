package parrot.lang.scheme.akka.runtime;

import parrot.lang.scheme.Value;

/** One explicit mapping between a type key and a Scheme value. */
public interface SchemeMessageCodec<T> {
    String typeKey();
    Class<T> javaType();
    Value toScheme(T value);
    T fromScheme(Value value);
}
