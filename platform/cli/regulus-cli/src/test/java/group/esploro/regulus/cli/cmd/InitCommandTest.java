package group.esploro.regulus.cli.cmd;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Path;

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