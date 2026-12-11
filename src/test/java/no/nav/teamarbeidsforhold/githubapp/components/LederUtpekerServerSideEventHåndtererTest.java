package no.nav.teamarbeidsforhold.githubapp.components;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

class LederUtpekerServerSideEventHåndtererTest {
    private final Sinks.Many<DataBuffer> førsteForbindelse = Sinks.many().unicast().onBackpressureBuffer();
    private final Sinks.Many<DataBuffer> nyForbindelse = Sinks.many().unicast().onBackpressureBuffer();
    private final AtomicInteger tilkoblinger = new AtomicInteger();
    private LederUtpeker lederUtpeker;
    private LederUtpekerServerSideEventHåndterer håndterer;
    private String hostname;

    @BeforeEach
    void sett_opp_lokale_hendelsesstrømmer() throws Exception {
        lederUtpeker = new LederUtpeker();
        hostname = InetAddress.getLocalHost().getHostName();
        final ApplicationEventPublisher publisher = hendelse -> lederUtpeker.onLeaderChanged(
                (LederUtpekerServerSideEventHåndterer.LederEndretHendelse) hendelse);
        final WebClient.Builder builder = WebClient.builder().exchangeFunction(_ -> Mono.defer(() -> {
            final Sinks.Many<DataBuffer> forbindelse =
                    tilkoblinger.incrementAndGet() == 1 ? førsteForbindelse : nyForbindelse;
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header("Content-Type", "text/event-stream")
                    .body(forbindelse.asFlux()).build());
        }));
        håndterer = new LederUtpekerServerSideEventHåndterer(builder, publisher);
        ReflectionTestUtils.setField(håndterer, "uri", URI.create("http://localhost/ledervalg"));
        håndterer.start();
    }

    @AfterEach
    void stopp_abonnementet() {
        if (håndterer != null) {
            håndterer.stopp();
        }
    }

    @Test
    void github_er_blokkert_inntil_leder_er_bekreftet() {
        assertFalse(lederUtpeker.erLeder());

        sendLeder(førsteForbindelse, hostname);

        assertTrue(lederUtpeker.erLeder());
    }

    @Test
    void strømfeil_fjerner_lederstatus_før_nytt_tilkoblingsforsøk() {
        sendLeder(førsteForbindelse, hostname);

        assertEquals(Sinks.EmitResult.OK, førsteForbindelse.tryEmitError(new IOException("Forbindelsen brutt")));

        assertFalse(lederUtpeker.erLeder());
        assertEquals(1, tilkoblinger.get());
    }

    @Test
    void normal_avslutning_av_strømmen_fjerner_lederstatus() {
        sendLeder(førsteForbindelse, hostname);

        assertEquals(Sinks.EmitResult.OK, førsteForbindelse.tryEmitComplete());

        assertFalse(lederUtpeker.erLeder());
    }

    @Test
    void ny_forbindelse_krever_en_ny_bekreftelse_før_poden_blir_leder() {
        sendLeder(førsteForbindelse, hostname);
        assertEquals(Sinks.EmitResult.OK, førsteForbindelse.tryEmitComplete());

        await().atMost(Duration.ofSeconds(5)).until(() -> tilkoblinger.get() == 2);

        assertFalse(lederUtpeker.erLeder());
        sendLeder(nyForbindelse, hostname);
        await().atMost(Duration.ofSeconds(5)).until(lederUtpeker::erLeder);
        sendLeder(nyForbindelse, "annen-pod");
        await().atMost(Duration.ofSeconds(5)).until(() -> !lederUtpeker.erLeder());
    }

    private void sendLeder(final Sinks.Many<DataBuffer> forbindelse, final String leder) {
        final String hendelse = "data: {\"name\":\"" + leder + "\",\"last_update\":\"2026-12-11T10:00:00\"}\n\n";
        assertEquals(Sinks.EmitResult.OK, forbindelse.tryEmitNext(DefaultDataBufferFactory.sharedInstance
                .wrap(hendelse.getBytes(StandardCharsets.UTF_8))));
    }
}
