package parrot.lang.scheme.akka.runtime;

/** Explicit lifecycle states reported by one Scheme actor runtime. */
public enum ActorRuntimeState {
    CREATED, STARTING, RUNNING, BUSY, WAITING, DRAINING, STOPPING, STOPPED, FAILED
}
