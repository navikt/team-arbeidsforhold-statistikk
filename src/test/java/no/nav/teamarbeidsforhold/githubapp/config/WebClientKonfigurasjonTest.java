package no.nav.teamarbeidsforhold.githubapp.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class WebClientKonfigurasjonTest {
    private final ApplicationContextRunner kontekst = new ApplicationContextRunner()
            .withUserConfiguration(WebClientKonfigurasjon.class, NvdKonfigurasjon.class);

    @Test
    void nvd_baseadresse_lekker_ikke_til_ny_builder() {
        kontekst.run(kontekst -> {
            assertThat(kontekst).hasNotFailed();
            final AtomicReference<URI> forespurtAdresse = new AtomicReference<>();
            final WebClient.Builder builder = kontekst.getBean(WebClient.Builder.class);

            final String respons = builder.exchangeFunction(forespørsel -> {
                forespurtAdresse.set(forespørsel.url());
                return Mono.just(ClientResponse.create(HttpStatus.OK).body("testbody").build());
            }).build().get().uri("/sse").retrieve().bodyToMono(String.class).block();

            assertThat(forespurtAdresse.get()).isEqualTo(URI.create("/sse"));
            assertThat(respons).isEqualTo("testbody");
        });
    }
}
