package no.nav.teamarbeidsforhold.githubapp.components;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.net.URI;
import java.time.Duration;
import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
@Profile("!local")
public class LederUtpekerServerSideEventHåndterer {

    private final WebClient.Builder builder;
    private final ApplicationEventPublisher publisher;

    @Value("${elector.sse.url}")
    private URI uri;

    private Disposable abonnement;

    @PostConstruct
    public void start() {
        final WebClient client = builder.build();

        abonnement = client.get()
                .uri(uri)
                .retrieve()
                .bodyToFlux(LederUtvelgerRespons.class)
                .concatWith(Mono.error(() -> new IllegalStateException("SSE for ledervalg ble avsluttet")))
                .doOnError(_ -> publisher.publishEvent(new LederEndretHendelse(null)))
                .retryWhen(Retry.backoff(Long.MAX_VALUE, Duration.ofSeconds(2))
                        .maxBackoff(Duration.ofMinutes(1))
                        .doBeforeRetry(rs -> log.warn("Retry SSE for leder utpeking pga feil: {}", rs.failure().toString()))
                )
                .subscribe(
                        response -> publisher.publishEvent(
                                new LederEndretHendelse(response.name())
                        ),
                        error -> log.error("SSE-feil gjør at vi gir opp", error)
                );
    }

    @PreDestroy
    public void stopp() {
        if (abonnement != null) {
            abonnement.dispose();
        }
        publisher.publishEvent(new LederEndretHendelse(null));
    }

    public record LederUtvelgerRespons(
            String name,
            LocalDateTime last_update
    ) {
    }

    public record LederEndretHendelse(String leder) {
    }
}