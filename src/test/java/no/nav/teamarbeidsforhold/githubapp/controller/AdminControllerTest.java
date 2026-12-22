package no.nav.teamarbeidsforhold.githubapp.controller;

import no.nav.teamarbeidsforhold.githubapp.components.GithubBestillinger;
import no.nav.teamarbeidsforhold.githubapp.components.KopierNaisApiData;
import no.nav.teamarbeidsforhold.githubapp.components.KopierNvdCveData;
import no.nav.teamarbeidsforhold.githubapp.config.SikkerhetsKonfigurasjon;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import static no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling.StatusEnum.PENDING;
import static no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringstype.REPOOVERSIKT;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminController.class)
@Import(SikkerhetsKonfigurasjon.class)
class AdminControllerTest {
    private static final String STI = "/api/admin/github-oppdateringer";
    private static final String AUTORISASJON = "Bearer test-token";
    private static final String ØNSKE = """
            {"type":"REPOOVERSIKT"}
            """;
    private static final UUID ID = UUID.fromString("036fc4e4-f03a-419b-9635-6d3e2cc9c1e7");
    private static final OffsetDateTime NÅ = OffsetDateTime.parse("2026-12-21T08:00:00Z");
    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private JwtDecoder jwtDecoder;
    @MockitoBean
    private GithubBestillinger bestillinger;
    @MockitoBean
    private KopierNvdCveData nvd;
    @MockitoBean
    private KopierNaisApiData nais;
    @MockitoBean
    private DataSource dataSource;

    @BeforeEach
    void godkjenn_testbrukeren() {
        when(jwtDecoder.decode("test-token")).thenReturn(Jwt.withTokenValue("test-token")
                .header("alg", "RS256").subject("test-user").build());
    }

    @Test
    void anonyme_kall_kan_verken_bestille_eller_lese_status() throws Exception {
        mvc.perform(post(STI).contentType(MediaType.APPLICATION_JSON).content(ØNSKE))
                .andExpect(status().isForbidden());
        mvc.perform(get(STI + "/" + ID)).andExpect(status().isUnauthorized());
        verifyNoInteractions(bestillinger);
    }

    @Test
    void bestillingen_krever_json_med_en_kjent_type() throws Exception {
        mvc.perform(post(STI).header(HttpHeaders.AUTHORIZATION, AUTORISASJON)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).content("type=REPOOVERSIKT"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post(STI).header(HttpHeaders.AUTHORIZATION, AUTORISASJON)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(STI).header(HttpHeaders.AUTHORIZATION, AUTORISASJON)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"ANNET\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(bestillinger);
    }

    @Test
    void innlogget_bruker_får_statusadresse_og_kan_lese_bestillingen() throws Exception {
        final GithubOppdateringsbestilling bestilling = new GithubOppdateringsbestilling(ID, REPOOVERSIKT, PENDING, NÅ, NÅ, 0);
        when(bestillinger.bestill(REPOOVERSIKT)).thenReturn(Optional.of(bestilling));
        when(bestillinger.hent(ID)).thenReturn(Optional.of(bestilling));

        mvc.perform(post(STI).header(HttpHeaders.AUTHORIZATION, AUTORISASJON)
                        .contentType(MediaType.APPLICATION_JSON).content(ØNSKE))
                .andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.LOCATION, STI + "/" + ID))
                .andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(get(STI + "/" + ID).header(HttpHeaders.AUTHORIZATION, AUTORISASJON))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.id").value(ID.toString()));
    }

    @Test
    void bestilling_avvises_når_en_jobb_nylig_ble_fullført() throws Exception {
        when(bestillinger.bestill(REPOOVERSIKT)).thenReturn(Optional.empty());
        mvc.perform(post(STI).header(HttpHeaders.AUTHORIZATION, AUTORISASJON)
                        .contentType(MediaType.APPLICATION_JSON).content(ØNSKE))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }
}
