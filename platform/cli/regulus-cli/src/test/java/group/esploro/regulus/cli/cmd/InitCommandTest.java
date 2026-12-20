package group.esploro.regulus.cli.cmd;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class InitCommandTest {

    @TempDir
    Path dir;

    @Test
    void rejectsUnknownProfile() {
        assertRejected("--profiles=uk-gpdr");
    }

    @Test
    void rejectsUnknownFramework() {
        assertRejected("--profiles=uk-gdpr", "--frameworks=iso-4201");
    }

    @Test
    void rejectsUnknownGrcAdapter() {
        assertRejected("--profiles=uk-gdpr", "--grc-adapter=foo");
    }

    @Test
    void rejectsInvalidAgentNames() {
        Path parent = dir.resolve("parent");
        Path absolute = dir.resolve("abs").toAbsolutePath();
        for (String bad : List.of("../x", "..\\x", absolute.toString(), "a/b", "..", ".", " ", "bad:name")) {
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            PrintStream originalErr = System.err;
            int code;
            try {
                System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
                code = new CommandLine(new InitCommand())
                        .execute(bad, "--dir=" + parent, "--profiles=uk-gdpr");
            } finally {
                System.setErr(originalErr);
            }
            assertThat(code).as("name=%s", bad).isEqualTo(2);
            assertThat(err.toString(StandardCharsets.UTF_8))
                    .contains("regulus init: invalid name '" + bad
                            + "': use a single directory name; pass --dir to choose where it goes");
        }
        assertThat(dir).isEmptyDirectory();
    }

    @Test
    void acceptsValidAgentName() {
        CommandLine cli = new CommandLine(new InitCommand());

        assertThat(cli.execute("my-agent", "--dir=" + dir, "--profiles=uk-gdpr")).isZero();
        assertThat(dir.resolve("my-agent").resolve("settings.gradle.kts")).exists();
    }

    private void assertRejected(String... options) {
        CommandLine cli = new CommandLine(new InitCommand());
        String[] args = new String[options.length + 2];
        args[0] = "demo";
        args[1] = "--dir=" + dir;
        System.arraycopy(options, 0, args, 2, options.length);

        assertThat(cli.execute(args)).isEqualTo(2);
        assertThat(dir.resolve("demo")).doesNotExist();
    }
}