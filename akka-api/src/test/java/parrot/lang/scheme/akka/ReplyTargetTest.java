package parrot.lang.scheme.akka;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ReplyTargetTest {
    @Test void completionIsSingleUse() throws Exception {
        AtomicInteger replies = new AtomicInteger();
        ReplyTarget target = ReplyTarget.of(message -> replies.incrementAndGet(), error -> { });
        target.reply(new SchemeMessage("reply", new byte[0]));
        assertEquals(1, replies.get());
        SchemeActorError error = assertThrows(SchemeActorError.class,
                () -> target.reply(new SchemeMessage("again", new byte[0])));
        assertEquals(SchemeActorError.Code.ASSERTION, error.code());
    }
}
