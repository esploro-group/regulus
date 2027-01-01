package group.esploro.regulus.adk.spring;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;

@AutoConfigureTestRestTemplate
@SpringBootTest(
    classes = RequestCorrelationIntegrationTest.TestApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
class RequestCorrelationIntegrationTest {

    @Autowired
    private TestRestTemplate client;

    @Test
    void propagatesRequestIdThroughHttpRequest() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-Id", "integration-request-001");

        ResponseEntity<String> response = client.exchange(
            "/correlation-test",
            HttpMethod.GET,
            new HttpEntity<Void>(headers),
            String.class
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();

        assertThat(response.getHeaders().getFirst("X-Request-Id"))
            .isEqualTo("integration-request-001");

        assertThat(response.getBody())
            .isEqualTo("integration-request-001");
    }

    @Test
    void generatesCorrelationIdWhenHeaderIsMissing() {
        ResponseEntity<String> response = client.getForEntity(
            "/correlation-test",
            String.class
        );

        String correlationId =
            response.getHeaders().getFirst("X-Request-Id");

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();

        assertThat(correlationId)
            .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

        assertThat(response.getBody()).isEqualTo(correlationId);
    }

    @SpringBootConfiguration
    @ImportAutoConfiguration({
        TomcatServletWebServerAutoConfiguration.class,
        DispatcherServletAutoConfiguration.class,
        WebMvcAutoConfiguration.class,
        RequestCorrelationAutoConfiguration.class
    })
    @Import(TestController.class)
    static class TestApplication {
    }

    @RestController
    static class TestController {

        @GetMapping("/correlation-test")
        String correlationId() {
            return MDC.get("correlationId");
        }
    }
}
