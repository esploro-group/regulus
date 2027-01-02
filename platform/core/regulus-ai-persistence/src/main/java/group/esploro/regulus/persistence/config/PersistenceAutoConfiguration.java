package group.esploro.regulus.persistence.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Auto-configuration for Regulus persistence layer.
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "regulus.ai.persistence", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(PersistenceProperties.class)
@EnableJpaRepositories(basePackages = "group.esploro.regulus.persistence.repository")
@EntityScan(basePackages = "group.esploro.regulus.persistence.entity")
public class PersistenceAutoConfiguration {

}
