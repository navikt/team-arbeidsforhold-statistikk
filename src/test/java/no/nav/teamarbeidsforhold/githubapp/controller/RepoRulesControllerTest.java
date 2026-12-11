package no.nav.teamarbeidsforhold.githubapp.controller;

import no.nav.teamarbeidsforhold.githubapp.components.RepoRegelLagring;
import no.nav.teamarbeidsforhold.githubapp.components.RepoRegler;
import no.nav.teamarbeidsforhold.githubapp.config.SikkerhetsKonfigurasjon;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRuleValue;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesColumn;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesOverview;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesRow;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.OffsetDateTime;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RepoRulesController.class)
@Import(SikkerhetsKonfigurasjon.class)
class RepoRulesControllerTest {
    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private RepoRegelLagring lagring;
    @MockitoBean
    private RepoRegler repoRegler;
    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void krever_innlogging_uten_å_kalle_tjenesten() throws Exception {
        mvc.perform(get("/api/repo-regler"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(lagring);
    }

    @Test
    void returnerer_generert_kontrakt_for_innlogget_bruker() throws Exception {
        when(jwtDecoder.decode("test-token")).thenReturn(Jwt.withTokenValue("test-token")
                .header("alg", "RS256").subject("test-user").build());
        final OffsetDateTime lastSuccess = OffsetDateTime.parse("2026-12-04T13:00:00Z");
        final RepoRulesColumn column = new RepoRulesColumn("dismissStale",
                "Godkjenninger forkastes ved nye commits");
        final RepoRuleValue ruleValue = new RepoRuleValue("dismissStale", RepoRuleValue.StatusEnum.UNKNOWN);
        final RepoRulesRow row = new RepoRulesRow("navikt/test", RepoRulesRow.StatusEnum.PARTIAL,
                List.of(ruleValue));
        final RepoRulesOverview overview = new RepoRulesOverview(RepoRulesOverview.StatusEnum.PARTIAL,
                List.of(column), List.of(row)).lastSuccess(lastSuccess);
        when(lagring.oversikt()).thenReturn(overview);

        mvc.perform(get("/api/repo-regler").header("Authorization", "Bearer test-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.columns[0].key").value("dismissStale"))
                .andExpect(jsonPath("$.columns[0].title").value("Godkjenninger forkastes ved nye commits"))
                .andExpect(jsonPath("$.repos[0].repository").value("navikt/test"))
                .andExpect(jsonPath("$.repos[0].status").value("PARTIAL"))
                .andExpect(jsonPath("$.repos[0].values[0].key").value("dismissStale"))
                .andExpect(jsonPath("$.repos[0].values[0].status").value("UNKNOWN"))
                .andExpect(jsonPath("$.repos[0].values[0].value").doesNotExist())
                .andExpect(jsonPath("$.lastSuccess").value("2026-12-04T13:00:00Z"));

        verify(lagring).oversikt();
        verifyNoInteractions(repoRegler);
    }
}
