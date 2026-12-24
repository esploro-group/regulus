package group.esploro.regulus.grc.importer;

import group.esploro.regulus.grc.GrcEvidenceEnvelope;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Reads an external system's audit export into canonical Regulus evidence records. */
public interface EvidenceImporter {

    /** Stable format identifier, for example {@code "closegate-ecs-jsonl"}. */
    String format();

    /**
     * Reads one export file.
     *
     * @throws IOException on a malformed line or row, with the line number in the message
     */
    List<GrcEvidenceEnvelope> read(Path file) throws IOException;
}
