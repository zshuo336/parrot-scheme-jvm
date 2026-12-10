package parrot.lang.scheme.akka;

import java.util.concurrent.CompletionStage;

/** Scheme-side behavior contract. Implementations execute inside the actor runtime. */
public interface SchemeBehavior {
    CompletionStage<Void> onStart(ActorInvocation context);
    CompletionStage<BehaviorDecision> onMessage(ActorInvocation context, SchemeMessage message);
    CompletionStage<Void> onStop(ActorInvocation context);
}
