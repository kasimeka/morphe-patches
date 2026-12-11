import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Offline repository invariant bug finder for morphe-patches: patch Kotlin and shell scripts. */
public final class BugFinder {

    private static final List<String> findings = new ArrayList<>();
    private static int checksRun = 0;

    private static void report(String rule, Path file, long line, String detail) {
        findings.add("[" + rule + "] " + file + ":" + line + " -> " + detail);
    }

    public static void main(String[] args) throws Exception {
        Path repoDir = Paths.get("").toAbsolutePath();
        analyzeKotlinPatchInvariants(repoDir, repoDir.resolve("patches/src/main/kotlin"));
        analyzeShellScripts(repoDir);

        System.out.println("Ran " + checksRun + " repository checks.");
        if (!findings.isEmpty()) {
            System.err.println("BUG FINDER DETECTED " + findings.size() + " ISSUE(S):");
            for (String f : findings) {
                System.err.println("  " + f);
            }
            System.exit(1);
        }
        System.out.println("Passed bug finder with 0 findings.");
    }

    private static void analyzeKotlinPatchInvariants(Path repoDir, Path patchesKtRoot) throws IOException {
        List<Path> ktFiles;
        try (Stream<Path> walk = Files.walk(patchesKtRoot)) {
            ktFiles = walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".kt"))
                    .sorted()
                    .collect(Collectors.toList());
        }
        for (Path kt : ktFiles) {
            checksRun++;
            Path rel = repoDir.relativize(kt);
            List<String> lines = Files.readAllLines(kt, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                int lineNo = i + 1;
                // Catch classic `reduce { acc, flag -> acc and flag }` bitwise mask regression
                if (line.contains("acc and flag")) {
                    report("BITMASK_REGRESSION", rel, lineNo, "Bitmask removeFlags regression (`acc and flag` instead of `acc or flag`)");
                }
                // Flag naive v$reg 4-bit invoke without checking register limit or range when manipulating viewRegister
                if (line.contains("invoke-static { v$viewRegister }") && !String.join("\n", lines).contains("invoke-static/range")) {
                    report("REGISTER_WIDTH_HAZARD", rel, lineNo, "4-bit invoke-static { v$viewRegister } without /range handling");
                }
            }
        }
    }

    private static void analyzeShellScripts(Path repoDir) throws IOException {
        for (String dir : new String[]{"scripts", "tests"}) {
            Path root = repoDir.resolve(dir);
            if (!Files.isDirectory(root)) continue;
            try (Stream<Path> walk = Files.walk(root)) {
                List<Path> scripts = walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".sh"))
                        .sorted()
                        .collect(Collectors.toList());
                for (Path sh : scripts) {
                    checksRun++;
                    Path rel = repoDir.relativize(sh);
                    if (!Files.isExecutable(sh)) {
                        report("SCRIPT_NOT_EXECUTABLE", rel, 1, "Shell script missing executable (+x) bit");
                    }
                    String text = Files.readString(sh, StandardCharsets.UTF_8);
                    if (!text.contains("set -e") && !text.contains("set -eu")) {
                        report("SCRIPT_MISSING_STRICT_MODE", rel, 1, "Shell script missing `set -e` / `set -eu`");
                    }
                }
            }
        }
    }
}
