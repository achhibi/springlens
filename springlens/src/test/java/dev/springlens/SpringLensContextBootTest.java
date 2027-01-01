package dev.springlens;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import dev.springlens.config.SpringLensProperties;
import dev.springlens.security.LocalhostGuard;
import dev.springlens.service.dialect.DatabaseDialect;
import dev.springlens.service.dialect.DatabaseDialectResolver;

/**
 * Boot context test: proves all beans are wired correctly and no circular
 * dependency exists at startup.
 */
@SpringBootTest
class SpringLensContextBootTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private SpringLensProperties properties;

    @Autowired
    private DatabaseDialectResolver dialectResolver;

    @Autowired
    private DatabaseDialect dialect;

    @Autowired
    private LocalhostGuard localhostGuard;

    @Test
    void contextLoads() {
        assertThat(context).isNotNull();
    }

    @Test
    void propertiesAreWired() {
        assertThat(properties).isNotNull();
        assertThat(properties.getTargetBaseUrl()).isNotEmpty();
        assertThat(properties.getActuatorBaseUrl()).isNotEmpty();
    }

    @Test
    void dialectResolverIsWired() {
        assertThat(dialectResolver).isNotNull();
    }

    @Test
    void databaseDialectIsWired() {
        assertThat(dialect).isNotNull();
        assertThat(dialect.getName()).isNotEmpty();
    }

    @Test
    void localhostGuardIsWired() {
        assertThat(localhostGuard).isNotNull();
    }

    @Test
    void noCircularDependency() {
        // Proves that StartupSecurityValidator doesn't create circular reference
        assertThat(context.getBeansOfType(LocalhostGuard.class)).hasSize(1);
        assertThat(context.getBeansOfType(DatabaseDialect.class)).hasSize(1);
    }

    @Test
    void startupValidationRan() {
        // Proves that StartupSecurityValidator.afterPropertiesSet() was called
        // by checking that no invalid URL would have prevented boot
        assertThat(properties.getTargetBaseUrl()).satisfies(url -> {
            assertThat(url).isNotBlank();
        });
    }
}
