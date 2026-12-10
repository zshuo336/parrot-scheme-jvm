package parrot.lang.scheme.akka.runtime;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ActorMailboxTest {
    @Test void capacityAndCloseAreExplicit() throws Exception {
        ActorMailbox<Integer> mailbox = new ActorMailbox<>(1);
        assertEquals(ActorMailbox.Offer.ACCEPTED, mailbox.offer(1));
        assertEquals(ActorMailbox.Offer.FULL, mailbox.offer(2));
        assertEquals(1, mailbox.take().orElseThrow());
        mailbox.close();
        assertEquals(ActorMailbox.Offer.CLOSED, mailbox.offer(3));
        assertTrue(mailbox.take().isEmpty());
    }
}
