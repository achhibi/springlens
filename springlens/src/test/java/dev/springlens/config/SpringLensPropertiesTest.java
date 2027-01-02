package dev.springlens.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SpringLensPropertiesTest {

    @Test
    void hasSafeLocalDefaults() {
        SpringLensProperties properties = new SpringLensProperties();

        assertThat(properties.getTargetBaseUrl()).isEqualTo("http://localhost:8080");
        assertThat(properties.getActuatorBaseUrl()).isEqualTo("http://localhost:8080/actuator");
        assertThat(properties.getDbUrl()).isEmpty();
        assertThat(properties.getDbUser()).isEmpty();
        assertThat(properties.getDbPassword()).isEmpty();
        assertThat(properties.getLogFile()).isEmpty();
        assertThat(properties.getAllowNonLocalhost()).isEqualTo("false");
        assertThat(properties.isAllowNonLocalhost()).isFalse();
        assertThat(properties.hasDb()).isFalse();
        assertThat(properties.hasLogFile()).isFalse();
        assertThat(properties.getOauth2()).isNotNull();
        assertThat(properties.getOauth2().isEnabled()).isFalse();
        assertThat(properties.getOauth2().isApplyToActuator()).isFalse();
        assertThat(properties.getOauth2().getRedirectUri()).isEqualTo("http://127.0.0.1:8765/callback");
        assertThat(properties.getOauth2().getAuthorizationTimeout()).isEqualTo(java.time.Duration.ofMinutes(2));
        assertThat(properties.getOauth2().hasClientSecret()).isFalse();
    }

    @Test
    void onlyLiteralTrueEnablesNonLocalhostAccess() {
        SpringLensProperties properties = new SpringLensProperties();

        for (String value : new String[] { "true", "TRUE", "True", "  true  " }) {
            properties.setAllowNonLocalhost(value);
            assertThat(properties.isAllowNonLocalhost()).as("value '%s'", value).isTrue();
        }
        for (String value : new String[] { "false", "1", "yes", "on", "t", "truthy", "", "  ", null }) {
            properties.setAllowNonLocalhost(value);
            assertThat(properties.isAllowNonLocalhost()).as("value '%s'", value).isFalse();
        }
    }

    @Test
    void normalizesBaseUrlsAndDetectsConfiguredValues() {
        SpringLensProperties properties = new SpringLensProperties();
        properties.setTargetBaseUrl("  http://localhost:9090/// ");
        properties.setActuatorBaseUrl("http://localhost:9090/actuator/");
        properties.setDbUrl("  jdbc:postgresql://localhost:5432/app  ");
        properties.setDbUser("reader");
        properties.setDbPassword("secret");
        properties.setLogFile("  /tmp/app.log ");

        assertThat(properties.normalizedTargetBaseUrl()).isEqualTo("http://localhost:9090");
        assertThat(properties.normalizedActuatorBaseUrl()).isEqualTo("http://localhost:9090/actuator");
        assertThat(properties.hasDb()).isTrue();
        assertThat(properties.hasLogFile()).isTrue();

        properties.setTargetBaseUrl(null);
        properties.setActuatorBaseUrl("///");
        properties.setDbUrl("   ");
        properties.setLogFile(null);
        assertThat(properties.normalizedTargetBaseUrl()).isEmpty();
        assertThat(properties.normalizedActuatorBaseUrl()).isEmpty();
        assertThat(properties.hasDb()).isFalse();
        assertThat(properties.hasLogFile()).isFalse();
    }

    @Test
    void oauth2ClientSecretDetectionIgnoresBlankValues() {
        SpringLensProperties properties = new SpringLensProperties();
        SpringLensProperties.OAuth2 oauth2 = properties.getOauth2();

        oauth2.setClientSecret("   ");
        assertThat(oauth2.hasClientSecret()).isFalse();
        oauth2.setClientSecret("secret");
        assertThat(oauth2.hasClientSecret()).isTrue();
        oauth2.setClientSecret(null);
        assertThat(oauth2.hasClientSecret()).isFalse();
    }
}
