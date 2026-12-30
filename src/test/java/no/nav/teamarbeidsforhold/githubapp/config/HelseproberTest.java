package no.nav.teamarbeidsforhold.githubapp.config;

import jakarta.servlet.Filter;
import no.nav.teamarbeidsforhold.githubapp.components.DatabaseHelse;
import no.nav.teamarbeidsforhold.githubapp.controller.Hovedsite;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.servlet.context.ServletWebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HelseproberTest.Oppsett.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.config.location=file:src/main/resources/application.yaml",
                "management.server.port=0",
                "spring.liquibase.enabled=false",
                "spring.data.jpa.repositories.enabled=false",
                "spring.sql.init.mode=never",
                "spring.security.oauth2.resourceserver.jwt.issuer-uri=https://innlogging.example.test",
                "spring.security.oauth2.resourceserver.jwt.audiences=test"
        })
class HelseproberTest {
    private static final String LIVENESS = "/actuator/health/liveness";
    private static final String READINESS = "/actuator/health/readiness";

    @Autowired
    private WebApplicationContext applikasjonskontekst;
    @Autowired
    private AtomicReference<WebApplicationContext> administrasjonskontekst;
    @MockitoBean
    private DataSource dataSource;
    @MockitoBean
    private JwtDecoder jwtDecoder;

    @BeforeEach
    public void gjør_databasen_tilgjengelig() throws SQLException {
        final Connection forbindelse = mock(Connection.class);
        when(forbindelse.isValid(1)).thenReturn(true);
        doReturn(forbindelse).when(dataSource).getConnection();
    }

    @Test
    public void probene_svarer_uten_innlogging_og_uten_detaljer() throws Exception {
        sjekkSvar(LIVENESS, 200, "UP");
        sjekkSvar(READINESS, 200, "UP");
    }

    @Test
    public void databasefeil_påvirker_readiness_men_ikke_liveness_og_readiness_tar_seg_opp_igjen() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("Simulert databasefeil"));

        sjekkSvar(READINESS, 503, "DOWN");
        sjekkSvar(LIVENESS, 200, "UP");

        gjør_databasen_tilgjengelig();
        sjekkSvar(READINESS, 200, "UP");
    }

    @Test
    public void en_frisk_database_er_ikke_nok_når_spring_ikke_tar_imot_trafikk() throws Exception {
        AvailabilityChangeEvent.publish(applikasjonskontekst, ReadinessState.REFUSING_TRAFFIC);
        try {
            sjekkSvar(READINESS, 503, "OUT_OF_SERVICE");
            sjekkSvar(LIVENESS, 200, "UP");
        } finally {
            AvailabilityChangeEvent.publish(applikasjonskontekst, ReadinessState.ACCEPTING_TRAFFIC);
        }
    }

    @Test
    public void unntaket_gjelder_kun_get_på_de_to_probene_på_administrasjonsporten() throws Exception {
        final MockMvc administrasjon = mvc(administrasjonskontekst.get());
        administrasjon.perform(get("/actuator/health")).andExpect(status().isUnauthorized());
        administrasjon.perform(get(READINESS + "/ikkereeltendepunkt")).andExpect(status().isUnauthorized());
        administrasjon.perform(head(LIVENESS)).andExpect(status().isUnauthorized());

        final MockMvc applikasjon = mvc(applikasjonskontekst);
        applikasjon.perform(get(LIVENESS)).andExpect(status().isUnauthorized());
        applikasjon.perform(get(READINESS)).andExpect(status().isUnauthorized());
        applikasjon.perform(get("/api/repo")).andExpect(status().isUnauthorized());
        applikasjon.perform(get("/api/admin/github-oppdateringer/1")).andExpect(status().isUnauthorized());
    }

    private void sjekkSvar(final String sti, final int statuskode, final String helsestatus) throws Exception {
        mvc(administrasjonskontekst.get()).perform(get(sti))
                .andExpect(status().is(statuskode))
                .andExpect(content().string("{\"status\":\"" + helsestatus + "\"}"));
    }

    private static MockMvc mvc(final WebApplicationContext kontekst) {
        return MockMvcBuilders.webAppContextSetup(kontekst)
                .addFilters(kontekst.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = HibernateJpaAutoConfiguration.class)
    @Import({SikkerhetsKonfigurasjon.class, DatabaseHelse.class, Hovedsite.class})
    static class Oppsett {
        @Bean
        public AtomicReference<WebApplicationContext> administrasjonskontekst() {
            return new AtomicReference<>();
        }

        @Bean
        public ApplicationListener<ServletWebServerInitializedEvent> finnAdministrasjonskontekst(
                final AtomicReference<WebApplicationContext> administrasjonskontekst) {
            return hendelse -> {
                if ("management".equals(hendelse.getApplicationContext().getServerNamespace())) {
                    administrasjonskontekst.set(hendelse.getApplicationContext());
                }
            };
        }
    }
}
