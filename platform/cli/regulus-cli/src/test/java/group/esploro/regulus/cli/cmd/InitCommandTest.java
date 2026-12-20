package group.esploro.regulus.cli.cmd;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class InitCommandTest {

    @TempDir
    Path dir;

    @Test
    void rejectsUnknownProfile() {
        String err = assertRejected("--profiles=uk-gpdr");
        assertThat(err).contains("regulus init: unknown profile 'uk-gpdr'");
    }

    @Test
    void rejectsUnknownFramework() {
        String err = assertRejected("--profiles=uk-gdpr", "--frameworks=iso-4201");
        assertThat(err).contains("regulus init: unknown framework 'iso-4201'");
    }

    @Test
    void rejectsUnknownGrcAdapter() {
        String err = assertRejected("--profiles=uk-gdpr", "--grc-adapter=foo");
        assertThat(err).contains("regulus init: unknown GRC adapter 'foo'");
    }

    @Test
    void rejectsExistingDirectory() throws Exception {
        Path existing = Files.createDirectory(dir.resolve("my-agent"));
        StringWriter err = new StringWriter();
        CommandLine cli = new CommandLine(new InitCommand()).setErr(new PrintWriter(err));

        int code = cli.execute("my-agent", "--dir=" + dir, "--profiles=uk-gdpr");

        assertThat(code).isEqualTo(2);
        assertThat(err.toString())
                .contains("regulus init: directory exists: " + existing.toAbsolutePath().normalize())
                .contains("--force");
    }

    @Test
    void rejectsInvalidAgentNames() {
        Path parent = dir.resolve("parent");
        Path absolute = dir.resolve("abs").toAbsolutePath();
        for (String bad : List.of("../x", "..\\x", absolute.toString(), "a/b", "..", ".", " ", "bad:name")) {
            StringWriter err = new StringWriter();
            int code = new CommandLine(new InitCommand())
                    .setErr(new PrintWriter(err))
                    .execute(bad, "--dir=" + parent, "--profiles=uk-gdpr");
            assertThat(code).as("name=%s", bad).isEqualTo(2);
            assertThat(err.toString())
                    .contains("regulus init: invalid name '" + bad
                            + "': use a single directory name; pass --dir to choose where it goes");
        }
        assertThat(dir).isEmptyDirectory();
    }

    @Test
    void acceptsValidAgentName() {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        CommandLine cli = new CommandLine(new InitCommand())
                .setOut(new PrintWriter(out))
                .setErr(new PrintWriter(err));

        assertThat(cli.execute("my-agent", "--dir=" + dir, "--profiles=uk-gdpr")).isZero();
        assertThat(dir.resolve("my-agent").resolve("settings.gradle.kts")).exists();
        assertThat(out.toString()).contains("created " + dir.resolve("my-agent").toAbsolutePath().normalize());
        assertThat(err.toString()).isEmpty();
    }

    @Test
    void ofFallsBackToStandardStreamsWithoutPicocliSpec() throws Exception {
        InitCommand cmd = InitCommand.of("direct-agent", List.of("uk-gdpr"), List.of(),
                "stdout", "europe-west2", "com.example.agent", null, dir);

        assertThat(cmd.call()).isZero();
        assertThat(dir.resolve("direct-agent").resolve("settings.gradle.kts")).exists();
    }

    private String assertRejected(String... options) {
        StringWriter err = new StringWriter();
        CommandLine cli = new CommandLine(new InitCommand()).setErr(new PrintWriter(err));
        String[] args = new String[options.length + 2];
        args[0] = "demo";
        args[1] = "--dir=" + dir;
        System.arraycopy(options, 0, args, 2, options.length);

        assertThat(cli.execute(args)).isEqualTo(2);
        assertThat(dir.resolve("demo")).doesNotExist();
        return err.toString();
    }
}