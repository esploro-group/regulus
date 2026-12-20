package group.esploro.regulus.observability.audit.integrity;

import group.esploro.regulus.observability.audit.AuditEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HashChainAuditChainTest {

    private static AuditEvent event(String message) {
        return AuditEvent.builder()
                .type(AuditEvent.EventType.LLM_CALL)
                .timestamp(Instant.parse("2026-05-22T10:00:00Z"))
                .correlationId("corr-" + message)
                .userId("u-1")
                .operation("llm.call")
                .resource("gemini-1.5")
                .outcome(AuditEvent.Outcome.SUCCESS)
                .message(message)
                .build();
    }

    @Test
    void appendBuildsContiguousChain() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            sealed.add(chain.append(event("e" + i)));
        }

        assertThat(sealed).hasSize(5);
        assertThat(sealed.get(0).previousEventHash()).isEqualTo(HashChainAuditChain.GENESIS_HASH);
        for (int i = 0; i < sealed.size(); i++) {
            assertThat(sealed.get(i).chainIndex()).isEqualTo(i);
        }
        for (int i = 1; i < sealed.size(); i++) {
            assertThat(sealed.get(i).previousEventHash())
                    .isEqualTo(sealed.get(i - 1).eventHash());
        }
    }

    @Test
    void verifyAcceptsIntactChain() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = List.of(
                chain.append(event("a")),
                chain.append(event("b")),
                chain.append(event("c")));

        assertThat(new HashChainAuditChain().verify(sealed)).isTrue();
    }

    @Test
    void verifyRejectsTamperedEvent() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = new ArrayList<>(List.of(
                chain.append(event("a")),
                chain.append(event("b")),
                chain.append(event("c"))));

        // Mutate the middle event's message — chain integrity must fail
        SealedAuditEvent tampered = sealed.get(1);
        AuditEvent mutated = AuditEvent.builder()
                .eventId(tampered.event().eventId())
                .type(tampered.event().type())
                .timestamp(tampered.event().timestamp())
                .correlationId(tampered.event().correlationId())
                .userId(tampered.event().userId())
                .operation(tampered.event().operation())
                .resource(tampered.event().resource())
                .outcome(tampered.event().outcome())
                .message("HACKED")
                .details(tampered.event().details() == null ? Map.of() : tampered.event().details())
                .metadata(tampered.event().metadata() == null ? Map.of() : tampered.event().metadata())
                .build();
        sealed.set(1, new SealedAuditEvent(
                mutated,
                tampered.chainIndex(),
                tampered.previousEventHash(),
                tampered.eventHash(),
                Optional.empty(),
                tampered.keyId()));

        assertThat(new HashChainAuditChain().verify(sealed)).isFalse();
    }

    @Test
    void verifyRejectsReordering() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = new ArrayList<>(List.of(
                chain.append(event("a")),
                chain.append(event("b")),
                chain.append(event("c"))));

        // Swap last two — chain indexes and previous-hashes break
        SealedAuditEvent two = sealed.get(2);
        sealed.set(2, sealed.get(1));
        sealed.set(1, two);

        assertThat(new HashChainAuditChain().verify(sealed)).isFalse();
    }

    @Test
    void emptyChainVerifiesTrue() {
        assertThat(new HashChainAuditChain().verify(List.of())).isTrue();
    }

    @Test
    void sealedEventCarriesTheChainId() {
        AuditChain chain = new HashChainAuditChain("writer-a", null);
        SealedAuditEvent sealed = chain.append(event("a"));

        assertThat(sealed.chainId()).isEqualTo("writer-a");
        assertThat(sealed.chainIndex()).isZero();
        assertThat(sealed.previousEventHash()).isEqualTo(HashChainAuditChain.GENESIS_HASH);
    }

    @Test
    void resumedChainContinuesIndexesAndPreviousHash() {
        AuditChain beforeRestart = new HashChainAuditChain("writer-a", null);
        SealedAuditEvent first = beforeRestart.append(event("a"));
        SealedAuditEvent second = beforeRestart.append(event("b"));

        AuditChain resumed = new HashChainAuditChain(
                "writer-a", new ChainHead(second.chainIndex(), second.eventHash()), null);
        SealedAuditEvent third = resumed.append(event("c"));

        assertThat(third.chainId()).isEqualTo("writer-a");
        assertThat(third.chainIndex()).isEqualTo(2);
        assertThat(third.previousEventHash()).isEqualTo(second.eventHash());
        assertThat(new HashChainAuditChain().verify(List.of(first, second, third))).isTrue();
    }

    @Test
    void verifyRejectsEventsFromDifferentChains() {
        List<SealedAuditEvent> mixed = List.of(
                new HashChainAuditChain("writer-a", null).append(event("a")),
                new HashChainAuditChain("writer-b", null).append(event("b")));

        assertThat(new HashChainAuditChain().verify(mixed)).isFalse();
    }

    @Test
    void firstFailureIsEmptyForIntactAndEmptyChains() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = List.of(
                chain.append(event("a")), chain.append(event("b")), chain.append(event("c")));

        assertThat(new HashChainAuditChain().firstFailure(sealed)).isEmpty();
        assertThat(new HashChainAuditChain().firstFailure(List.of())).isEmpty();
        assertThat(new HashChainAuditChain().firstFailure(null)).isEmpty();
    }

    @Test
    void firstFailureReportsEventHashMismatch() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = new ArrayList<>(List.of(
                chain.append(event("a")), chain.append(event("b")), chain.append(event("c"))));
        SealedAuditEvent tampered = sealed.get(1);
        AuditEvent mutated = AuditEvent.builder()
                .eventId(tampered.event().eventId())
                .type(tampered.event().type())
                .timestamp(tampered.event().timestamp())
                .correlationId(tampered.event().correlationId())
                .userId(tampered.event().userId())
                .operation(tampered.event().operation())
                .resource(tampered.event().resource())
                .outcome(tampered.event().outcome())
                .message("HACKED")
                .details(tampered.event().details() == null ? Map.of() : tampered.event().details())
                .metadata(tampered.event().metadata() == null ? Map.of() : tampered.event().metadata())
                .build();
        sealed.set(1, new SealedAuditEvent(mutated, tampered.chainId(), tampered.chainIndex(),
                tampered.previousEventHash(), tampered.eventHash(), Optional.empty(), tampered.keyId()));

        Optional<HashChainAuditChain.ChainFailure> failure =
                new HashChainAuditChain().firstFailure(sealed);

        assertThat(failure).isPresent();
        assertThat(failure.get().chainIndex()).isEqualTo(1);
        assertThat(failure.get().reason()).isEqualTo(HashChainAuditChain.FailureReason.EVENT_HASH_MISMATCH);
    }

    @Test
    void firstFailureReportsPreviousHashMismatch() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> sealed = new ArrayList<>(List.of(
                chain.append(event("a")), chain.append(event("b"))));
        SealedAuditEvent second = sealed.get(1);
        sealed.set(1, new SealedAuditEvent(second.event(), second.chainId(), second.chainIndex(),
                "f".repeat(64), second.eventHash(), Optional.empty(), second.keyId()));

        Optional<HashChainAuditChain.ChainFailure> failure =
                new HashChainAuditChain().firstFailure(sealed);

        assertThat(failure).isPresent();
        assertThat(failure.get().chainIndex()).isEqualTo(1);
        assertThat(failure.get().reason()).isEqualTo(HashChainAuditChain.FailureReason.PREVIOUS_HASH_MISMATCH);
    }

    @Test
    void firstFailureReportsIndexGap() {
        AuditChain chain = new HashChainAuditChain();
        List<SealedAuditEvent> all = new ArrayList<>(List.of(
                chain.append(event("a")), chain.append(event("b")), chain.append(event("c"))));
        List<SealedAuditEvent> gap = List.of(all.get(0), all.get(2)); // index 1 is missing

        Optional<HashChainAuditChain.ChainFailure> failure =
                new HashChainAuditChain().firstFailure(gap);

        assertThat(failure).isPresent();
        assertThat(failure.get().chainIndex()).isEqualTo(2);
        assertThat(failure.get().reason()).isEqualTo(HashChainAuditChain.FailureReason.INDEX_GAP);
    }

    @Test
    void firstFailureReportsChainIdMismatch() {
        List<SealedAuditEvent> mixed = List.of(
                new HashChainAuditChain("writer-a", null).append(event("a")),
                new HashChainAuditChain("writer-b", null).append(event("b")));

        Optional<HashChainAuditChain.ChainFailure> failure =
                new HashChainAuditChain().firstFailure(mixed);

        assertThat(failure).isPresent();
        assertThat(failure.get().chainIndex()).isEqualTo(0);
        assertThat(failure.get().reason()).isEqualTo(HashChainAuditChain.FailureReason.CHAIN_ID_MISMATCH);
    }

    @Test
    void chainHeadRejectsInvalidPositions() {
        assertThatThrownBy(() -> new ChainHead(-1, "hash")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChainHead(0, "  ")).isInstanceOf(IllegalArgumentException.class);
        assertThat(new ChainHead(4, "hash").nextIndex()).isEqualTo(5L);
    }
}
