package dev.springlens.config;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Network access configuration: the RestClient shared by the Actuator and target clients.
 */
@Configuration
public class HttpClientConfig {

    /** Connect timeout for calls to the target application. */
    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    /** Read timeout for calls to the target application. */
    public static final Duration READ_TIMEOUT = Duration.ofSeconds(30);

    /**
     * Creates the HTTP client shared by the MCP tools.
     *
     * <p>The JDK {@link HttpClient} is built explicitly so that the connect timeout is applied and redirects
     * are never followed (a redirect could leave the validated local scope).</p>
     *
     * @return RestClient backed by a JDK client with bounded timeouts and {@code Redirect.NEVER}
     */
    @Bean
    public RestClient restClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder()
                .requestFactory(factory)
                .build();
    }
}
