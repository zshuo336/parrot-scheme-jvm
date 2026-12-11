package parrot.lang.scheme;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.channels.AsynchronousByteChannel;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Consumer;

/** Borrowed streams, or explicitly session-owned asynchronous channels. */
public final class HostIO {
    final InputStream input;
    final OutputStream output,error;
    final ChannelFactory channelFactory;
    final Duration operationTimeout;

    /** Must return promptly. The factory owns any partial setup if it throws. */
    @FunctionalInterface public interface ChannelFactory {
        Channels open() throws IOException;
    }
    /** Ownership of these channels transfers to one VM session when the factory returns. */
    public static final class Channels {
        public final AsynchronousByteChannel input,output,error;
        public Channels(AsynchronousByteChannel input,AsynchronousByteChannel output,AsynchronousByteChannel error) {
            this.input=Objects.requireNonNull(input); this.output=Objects.requireNonNull(output);
            this.error=Objects.requireNonNull(error);
        }
    }
    /** Each evaluation/expansion/interaction obtains its own channels and closes them on exit. */
    public static HostIO ownedChannels(ChannelFactory factory,Duration operationTimeout) {
        return new HostIO(factory,operationTimeout);
    }
    private HostIO(ChannelFactory factory,Duration timeout) {
        channelFactory=Objects.requireNonNull(factory); operationTimeout=Objects.requireNonNull(timeout);
        final long nanos;
        try { nanos=timeout.toNanos(); }
        catch(ArithmeticException failure) { throw new IllegalArgumentException("Channel timeout exceeds monotonic range",failure); }
        if(nanos<=0||nanos>Long.MAX_VALUE/4)throw new IllegalArgumentException("Channel timeout must be positive and within monotonic range");
        input=null; output=null; error=null;
    }
    public HostIO(InputStream input,OutputStream output,OutputStream error) {
        this.input=Objects.requireNonNull(input); this.output=Objects.requireNonNull(output); this.error=Objects.requireNonNull(error);
        channelFactory=null; operationTimeout=null;
    }
    /** Silent, empty host I/O used by restricted security profiles to cut off stdin/stdout/stderr. */
    public static HostIO discard() {
        return new HostIO(new ByteArrayInputStream(new byte[0]), OutputStream.nullOutputStream(), OutputStream.nullOutputStream());
    }
    static HostIO callback(Consumer<String> output) {
        CallbackStream sink=new CallbackStream(output);
        return new HostIO(new ByteArrayInputStream(new byte[0]),sink,sink);
    }
    private static final class CallbackStream extends OutputStream {
        private final Consumer<String> output;
        private final java.nio.charset.CharsetDecoder decoder=StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE);
        private final ByteBuffer pending=ByteBuffer.allocate(8);
        private final CharBuffer characters=CharBuffer.allocate(8);
        CallbackStream(Consumer<String> output) { this.output=output; }
        public void write(int octet) {
            pending.put((byte)octet); pending.flip(); characters.clear();
            decoder.decode(pending,characters,false); pending.compact(); characters.flip();
            if(characters.hasRemaining())output.accept(characters.toString());
        }
        void finish() {
            pending.flip(); characters.clear();
            decoder.decode(pending,characters,true); decoder.flush(characters); characters.flip();
            if(characters.hasRemaining())output.accept(characters.toString());
        }
    }
    void finish() throws IOException {
        Throwable failure=null;
        OutputStream[] sinks=error==output ? new OutputStream[]{output} : new OutputStream[]{output,error};
        for(OutputStream sink:sinks) {
            try { if(sink instanceof CallbackStream)((CallbackStream)sink).finish(); sink.flush(); }
            catch(IOException|RuntimeException next) { if(failure==null)failure=next; else failure.addSuppressed(next); }
        }
        if(failure instanceof IOException)throw (IOException)failure;
        if(failure!=null)throw (RuntimeException)failure;
    }
}
