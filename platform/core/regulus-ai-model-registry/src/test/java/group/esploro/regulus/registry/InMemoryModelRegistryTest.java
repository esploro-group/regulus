package group.esploro.regulus.registry;

import group.esploro.regulus.registry.ModelRegistryEntry.ModelType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class InMemoryModelRegistryTest {

    private final InMemoryModelRegistry registry = new InMemoryModelRegistry();

    @Test
    void getLatestVersionOrdersVersionsNumericallyNotAsStrings() {
        register("m", "1.9.0");
        register("m", "1.10.0");

        assertThat(registry.getLatestVersion("m").orElseThrow().version()).isEqualTo("1.10.0");
    }

    @Test
    void getVersionsByNameReturnsNewestFirst() {
        register("m", "1.2");
        register("m", "1.9.0");
        register("m", "2.0.0");
        register("m", "1.10.0");

        List<String> versions = registry.getVersionsByName("m").stream()
                .map(ModelRegistryEntry::version)
                .toList();

        assertThat(versions).containsExactly("2.0.0", "1.10.0", "1.9.0", "1.2");
    }

    @Test
    void nonNumericVersionsDoNotThrow() {
        register("m", "1.0.0-rc1");
        register("m", "1.0.0");
        register("m", "1.0.1");
        register("m", "1.10.0");
        register("m", "1.9a");

        assertThatCode(() -> {
            registry.getVersionsByName("m");
            registry.getLatestVersion("m");
        }).doesNotThrowAnyException();
        assertThat(registry.getVersionsByName("m")).hasSize(5);
    }

    private void register(String name, String version) {
        registry.register(ModelRegistryEntry.builder()
                .name(name)
                .version(version)
                .type(ModelType.LLM)
                .build());
    }
}
