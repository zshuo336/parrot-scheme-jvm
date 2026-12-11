package parrot.lang.scheme.actor.launcher;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import parrot.lang.scheme.ResourceLimits;
import parrot.lang.scheme.akka.SchemeMessage;
import parrot.lang.scheme.akka.runtime.RuntimeSettings;

/**
 * Zero-Java CLI entrypoint for launching a pure Scheme actor application.
 */
public final class ActorLauncherMain {

    private ActorLauncherMain() {}

    public static void main(String[] args) throws Exception {
        CliOptions options;
        try {
            options = CliOptions.parse(args);
        } catch (IllegalArgumentException error) {
            System.err.println("Error: " + error.getMessage());
            printUsage();
            System.exit(2);
            return;
        }

        if (options.help) {
            printUsage();
            return;
        }

        RuntimeSettings defaults = RuntimeSettings.defaults();
        RuntimeSettings settings = new RuntimeSettings(
                options.mailboxCapacity,
                options.instructionBudget,
                defaults.askTimeout(),
                Duration.ofMillis(options.shutdownTimeoutMs),
                ResourceLimits.DEFAULT,
                options.maxActors);

        SchemeActorLauncher.Builder builder = SchemeActorLauncher.builder()
                .systemName(options.systemName)
                .rootActorName(options.rootActorName)
                .entryFile(options.entryFile)
                .runtimeSettings(settings)
                .shutdownTimeout(Duration.ofMillis(options.shutdownTimeoutMs));
        if (options.configFile != null) {
            builder.configFile(options.configFile);
        }

        SchemeActorLauncher.LaunchedSystem launched = builder.start();
        Thread shutdownHook = new Thread(launched::close, "parrot-actor-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        if (options.askPayload != null) {
            try {
                SchemeMessage request = new SchemeMessage(
                        options.askType,
                        options.askPayload.getBytes(StandardCharsets.UTF_8));
                SchemeMessage reply = launched
                        .askRoot(request, Duration.ofMillis(options.askTimeoutMs))
                        .toCompletableFuture()
                        .get(options.askTimeoutMs + 2000L, TimeUnit.MILLISECONDS);
                System.out.println(new String(reply.payload(), StandardCharsets.UTF_8));
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdownHook);
                } catch (IllegalStateException ignored) {
                    // JVM is already shutting down.
                }
                launched.close();
            }
            return;
        }

        System.err.println("Started actor system '" + options.systemName
                + "' with root actor '" + launched.rootHandle().path()
                + "'. Press Ctrl+C to drain and exit.");
        launched.awaitShutdown();
    }

    static void printUsage() {
        System.out.println("Usage: parrot-scheme-actor --entry <file.ss> [options]\n"
                + "\n"
                + "Options:\n"
                + "  --entry <file.ss>             Entry Scheme actor script (or pass as positional arg)\n"
                + "  --system <name>               Actor system name (default: parrot-actor)\n"
                + "  --name <actor-name>           Root Scheme actor name (default: root)\n"
                + "  --config <file.conf>          Optional HOCON configuration file\n"
                + "  --max-actors <n>              Max live Scheme actors (default: 4096)\n"
                + "  --mailbox-capacity <n>        Per-actor mailbox capacity (default: 1024)\n"
                + "  --instruction-budget <n>      Per-message instruction budget (default: 10000000)\n"
                + "  --shutdown-timeout-ms <ms>    Graceful drain timeout in ms (default: 5000)\n"
                + "  --ask <text>                  Send one ask message to root actor, print reply, and exit\n"
                + "  --ask-type <type-key>         Type key for --ask (default: bin:parrot.text#v1)\n"
                + "  --ask-timeout-ms <ms>         Timeout for --ask in ms (default: 5000)\n"
                + "  -h, --help                    Show this help message");
    }

    static final class CliOptions {
        boolean help;
        Path entryFile;
        String systemName = "parrot-actor";
        String rootActorName = "root";
        Path configFile;
        int maxActors = RuntimeSettings.defaults().maxActors();
        int mailboxCapacity = RuntimeSettings.defaults().mailboxCapacity();
        long instructionBudget = RuntimeSettings.defaults().instructionBudget();
        long shutdownTimeoutMs = 5000L;
        String askPayload;
        String askType = "bin:parrot.text#v1";
        long askTimeoutMs = 5000L;

        static CliOptions parse(String[] args) {
            CliOptions opts = new CliOptions();
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "-h":
                    case "--help":
                        opts.help = true;
                        return opts;
                    case "--entry":
                        opts.entryFile = Path.of(nextValue(args, ++i, arg));
                        break;
                    case "--system":
                        opts.systemName = nextValue(args, ++i, arg);
                        break;
                    case "--name":
                        opts.rootActorName = nextValue(args, ++i, arg);
                        break;
                    case "--config":
                        opts.configFile = Path.of(nextValue(args, ++i, arg));
                        break;
                    case "--max-actors":
                        opts.maxActors = Integer.parseInt(nextValue(args, ++i, arg));
                        break;
                    case "--mailbox-capacity":
                        opts.mailboxCapacity = Integer.parseInt(nextValue(args, ++i, arg));
                        break;
                    case "--instruction-budget":
                        opts.instructionBudget = Long.parseLong(nextValue(args, ++i, arg));
                        break;
                    case "--shutdown-timeout-ms":
                        opts.shutdownTimeoutMs = Long.parseLong(nextValue(args, ++i, arg));
                        break;
                    case "--ask":
                        opts.askPayload = nextValue(args, ++i, arg);
                        break;
                    case "--ask-type":
                        opts.askType = nextValue(args, ++i, arg);
                        break;
                    case "--ask-timeout-ms":
                        opts.askTimeoutMs = Long.parseLong(nextValue(args, ++i, arg));
                        break;
                    default:
                        if (arg.startsWith("-")) {
                            throw new IllegalArgumentException("Unknown option: " + arg);
                        }
                        if (opts.entryFile != null) {
                            throw new IllegalArgumentException("Unexpected extra argument: " + arg);
                        }
                        opts.entryFile = Path.of(arg);
                        break;
                }
            }
            if (!opts.help && opts.entryFile == null) {
                throw new IllegalArgumentException("Missing required --entry <file.ss>");
            }
            return opts;
        }

        private static String nextValue(String[] args, int index, String flag) {
            if (index >= args.length) {
                throw new IllegalArgumentException("Missing value for " + flag);
            }
            return args[index];
        }
    }
}
