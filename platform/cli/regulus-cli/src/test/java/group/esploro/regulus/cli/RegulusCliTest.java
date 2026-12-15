package group.esploro.regulus.cli;

import java.io.PrintWriter;
import java.io.StringWriter;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import group.esploro.regulus.cli.scaffold.Scaffold;

import static org.assertj.core.api.Assertions.assertThat;

class RegulusCliTest {

    @Test
    void versionFallsBackToDevWithoutManifest() {
        assertThat(RegulusCli.resolveVersion(null)).isEqualTo("dev");
        assertThat(RegulusCli.resolveVersion("0.2.1")).isEqualTo("0.2.1");
    }

    @Test
    void cliAndScaffoldUseTheSameVersion() {
        StringWriter output = new StringWriter();
        CommandLine cli = new CommandLine(new RegulusCli()).setOut(new PrintWriter(output));

        assertThat(cli.execute("--version")).isZero();
        assertThat(output.toString().strip()).isEqualTo("Regulus CLI " + Scaffold.DEFAULT_REGULUS_VERSION);
    }
}
