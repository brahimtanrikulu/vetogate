package dev.vetogate.auditcli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Independent command-line verifier for Vetogate hash-chained audit logs.
 * <p>
 * Usage:
 * <ul>
 * <li>{@code verify --jdbc-url <url> --user <u> --password-env <ENV_NAME>}</li>
 * <li>{@code verify --file <export.ndjson>}</li>
 * <li>Optional: {@code --checkpoint <checkpoints.jsonl>} and
 * {@code --checkpoint-secret-env <ENV_NAME>}</li>
 * </ul>
 * Exit codes: 0 = valid, 1 = broken chain, 2 = checkpoint mismatch, 64 = usage error.
 */
public final class AuditCli {

    public static final int EXIT_VALID = 0;

    public static final int EXIT_BROKEN = 1;

    public static final int EXIT_CHECKPOINT_MISMATCH = 2;

    public static final int EXIT_USAGE = 64;

    private AuditCli() {
    }

    public static void main(String[] args) {
        int code = run(args, System.out, System.getenv());
        System.exit(code);
    }

    /**
     * Testable CLI entry point.
     *
     * @param args command-line arguments
     * @param out  destination stream for human-readable output
     * @param env  environment variable map used to resolve {@code --password-env} and
     *             {@code --checkpoint-secret-env}
     * @return process exit code (0 = valid, 1 = broken, 2 = checkpoint mismatch, 64 = usage error)
     */
    public static int run(String[] args, PrintStream out, Map<String, String> env) {
        Objects.requireNonNull(out, "out");
        Map<String, String> safeEnv = env == null ? Map.of() : env;
        if (args == null || args.length == 0) {
            printUsage(out, "Missing command.");
            return EXIT_USAGE;
        }
        if ("--help".equals(args[0]) || "-h".equals(args[0])) {
            printUsage(out, null);
            return EXIT_USAGE;
        }
        if (!"verify".equals(args[0])) {
            printUsage(out, "Unknown command: " + args[0]);
            return EXIT_USAGE;
        }

        String jdbcUrl = null;
        String user = null;
        String passwordEnv = null;
        String file = null;
        String checkpointPath = null;
        String checkpointSecretEnv = null;

        for (int i = 1; i < args.length; i++) {
            String flag = args[i];
            switch (flag) {
                case "--jdbc-url" -> {
                    if (++i >= args.length) {
                        printUsage(out, "Missing value for --jdbc-url");
                        return EXIT_USAGE;
                    }
                    jdbcUrl = args[i];
                }
                case "--user" -> {
                    if (++i >= args.length) {
                        printUsage(out, "Missing value for --user");
                        return EXIT_USAGE;
                    }
                    user = args[i];
                }
                case "--password-env" -> {
                    if (++i >= args.length) {
                        printUsage(out, "Missing value for --password-env");
                        return EXIT_USAGE;
                    }
                    passwordEnv = args[i];
                }
                case "--password" -> {
                    printUsage(out, "Passwords must not be passed as CLI arguments; use --password-env <ENV_NAME>.");
                    return EXIT_USAGE;
                }
                case "--file" -> {
                    if (++i >= args.length) {
                        printUsage(out, "Missing value for --file");
                        return EXIT_USAGE;
                    }
                    file = args[i];
                }
                case "--checkpoint" -> {
                    if (++i >= args.length) {
                        printUsage(out, "Missing value for --checkpoint");
                        return EXIT_USAGE;
                    }
                    checkpointPath = args[i];
                }
                case "--checkpoint-secret-env" -> {
                    if (++i >= args.length) {
                        printUsage(out, "Missing value for --checkpoint-secret-env");
                        return EXIT_USAGE;
                    }
                    checkpointSecretEnv = args[i];
                }
                case "--help", "-h" -> {
                    printUsage(out, null);
                    return EXIT_USAGE;
                }
                default -> {
                    printUsage(out, "Unknown option: " + flag);
                    return EXIT_USAGE;
                }
            }
        }

        boolean hasJdbc = jdbcUrl != null || user != null || passwordEnv != null;
        boolean hasFile = file != null;
        if (hasJdbc == hasFile) {
            printUsage(out, "Specify either --jdbc-url/--user/--password-env or --file (not both).");
            return EXIT_USAGE;
        }
        if (checkpointSecretEnv != null && checkpointPath == null) {
            printUsage(out, "--checkpoint-secret-env requires --checkpoint.");
            return EXIT_USAGE;
        }

        AuditSource source;
        if (hasJdbc) {
            if (isBlank(jdbcUrl) || isBlank(user) || isBlank(passwordEnv)) {
                printUsage(out, "--jdbc-url, --user, and --password-env are all required for database verification.");
                return EXIT_USAGE;
            }
            String password = safeEnv.get(passwordEnv);
            if (password == null) {
                out.println("ERROR: Environment variable '" + passwordEnv + "' is not set.");
                return EXIT_USAGE;
            }
            source = new PostgresAuditSource(jdbcUrl, user, password);
        }
        else {
            if (isBlank(file)) {
                printUsage(out, "--file path must not be blank.");
                return EXIT_USAGE;
            }
            Path exportPath = Path.of(file);
            if (!Files.isRegularFile(exportPath)) {
                out.println("ERROR: Audit export file not found: " + exportPath);
                return EXIT_USAGE;
            }
            source = new NdjsonAuditSource(exportPath);
        }

        List<CheckpointFile.Checkpoint> checkpoints = List.of();
        String checkpointSecret = null;
        if (checkpointPath != null) {
            Path cpFile = Path.of(checkpointPath);
            if (!Files.isRegularFile(cpFile)) {
                out.println("ERROR: Checkpoint file not found: " + cpFile);
                return EXIT_USAGE;
            }
            if (checkpointSecretEnv != null) {
                checkpointSecret = safeEnv.get(checkpointSecretEnv);
                if (isBlank(checkpointSecret)) {
                    out.println("ERROR: Environment variable '" + checkpointSecretEnv + "' is not set or blank.");
                    return EXIT_USAGE;
                }
            }
            try {
                checkpoints = CheckpointFile.read(cpFile);
            }
            catch (CheckpointFile.InvalidCheckpointException e) {
                out.println("CHECKPOINT MISMATCH: " + e.getMessage());
                return EXIT_CHECKPOINT_MISMATCH;
            }
            catch (IOException e) {
                out.println("ERROR: Unable to read checkpoint file: " + e.getMessage());
                return EXIT_USAGE;
            }
        }

        ChainVerifier verifier = new ChainVerifier();
        ChainVerifier.VerificationOutcome outcome;
        try {
            outcome = verifier.verify(source, checkpoints, checkpointSecret);
        }
        catch (NdjsonAuditSource.MalformedAuditLineException e) {
            out.println("CHAIN BROKEN: seq " + e.lineNumber() + " (malformed_record)");
            out.println("  detail: " + e.getMessage());
            return EXIT_BROKEN;
        }
        catch (Exception e) {
            out.println("ERROR: Verification failed: " + e.getMessage());
            return EXIT_BROKEN;
        }

        return switch (outcome) {
            case ChainVerifier.VerificationOutcome.Valid valid -> {
                String head = valid.headHash() == null ? "none" : valid.headHash();
                out.println("CHAIN VALID: " + valid.count() + " records, last seq "
                        + valid.lastSeq() + ", head hash " + head);
                yield EXIT_VALID;
            }
            case ChainVerifier.VerificationOutcome.Broken broken -> {
                out.println("CHAIN BROKEN: seq " + broken.seq() + " (" + broken.reason() + ")");
                out.println("  expected: " + broken.expected());
                out.println("  actual:   " + broken.actual());
                yield EXIT_BROKEN;
            }
            case ChainVerifier.VerificationOutcome.CheckpointMismatch mismatch -> {
                out.println("CHECKPOINT MISMATCH: " + mismatch.message());
                yield EXIT_CHECKPOINT_MISMATCH;
            }
        };
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void printUsage(PrintStream out, String error) {
        if (error != null) {
            out.println("ERROR: " + error);
        }
        out.println("Usage:");
        out.println("  verify --jdbc-url <url> --user <user> --password-env <ENV_NAME>"
                + " [--checkpoint <file> [--checkpoint-secret-env <ENV_NAME>]]");
        out.println("  verify --file <export.ndjson>"
                + " [--checkpoint <file> [--checkpoint-secret-env <ENV_NAME>]]");
    }
}
