package no.nav.teamarbeidsforhold.githubapp.components;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.WireMockServer;
import no.nav.teamarbeidsforhold.githubapp.components.RepoSynkronisering.Repodata;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.Repo;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesOverview;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesRow;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRegelInnhentingRepository;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRegeldataRepository;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GitHub;
import org.kohsuke.github.GitHubBuilder;
import org.kohsuke.github.GHRepository;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;

import static no.nav.teamarbeidsforhold.githubapp.components.GithubOppdateringsKø.Resultat.*;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest
@Import({Lagring.class, RepoRegelLagring.class, RepoSynkronisering.class, RepoRegelTolkning.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RepoReglerTest {
    private static final Instant NÅ = Instant.parse("2026-12-04T12:00:00Z");
    @Autowired
    private RepoRegelLagring lagring;
    @Autowired
    private Lagring repooversikt;
    @Autowired
    private RepoRegeldataRepository regeldata;
    @Autowired
    private RepoRegelInnhentingRepository innhentinger;
    @Autowired
    private RepoRepository repoer;
    @Autowired
    private PlatformTransactionManager transactionManager;
    private final GithubOppdateringsKø kø = mock(GithubOppdateringsKø.class);
    private RepoRegler regler;
    private final WireMockServer server = new WireMockServer(options().dynamicPort());
    private GitHub api;

    @BeforeEach
    void sett_opp_lokal_github() throws IOException {
        new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
            regeldata.deleteAll();
            innhentinger.deleteAll();
            repoer.deleteAll();
        });
        regler = new RepoRegler(lagring, Optional.of(kø), Optional.empty(),
                new RepoRegelTolkning(), Clock.fixed(NÅ, ZoneOffset.UTC));
        server.start();
        api = new GitHubBuilder().withEndpoint(server.baseUrl()).withAppInstallationToken("test-token").build();
        when(kø.oppdater(regler)).thenReturn(KØLAGT);
        stub("/orgs/navikt", "{\"login\":\"navikt\",\"id\":1}");
        stub("/orgs/navikt/teams/arbeidsforhold",
                "{\"id\":1,\"slug\":\"arbeidsforhold\",\"organization\":{\"login\":\"navikt\"}}");
        teamrepoer("[]");
    }

    @AfterEach
    void stopp_lokal_github() {
        server.stop();
    }

    @Test
    void kølegger_bare_en_oppdatering_og_returnerer_status_mens_den_venter() {
        regler.oppdaterVedBehov();
        assertEquals(RepoRulesOverview.StatusEnum.UPDATING, regler.oversikt().getStatus());
        regler.oppdaterVedBehov();
        assertEquals(RepoRulesOverview.StatusEnum.UPDATING, regler.oversikt().getStatus());
        verify(kø, times(1)).oppdater(regler);
        assertTrue(innhentinger.findAll().isEmpty());
    }

    @Test
    void leser_stor_numerisk_github_id_og_avviser_svar_uten_id() throws IOException {
        final String json = """
                {"id":8000000000,"full_name":"navikt/test","clone_url":"https://github.com/navikt/test.git",
                 "default_branch":"main","archived":false}
                """;
        final GHRepository repo = GitHub.getMappingObjectReader().forType(GHRepository.class).readValue(json);
        final Repodata metadata = Repodata.fraGithub(repo);
        lagring.lagre(NÅ, List.of(metadata), List.of(new RepoRegelTolkning().rad("navikt/test", "main",
                RepoRegelTolkning.Regelkilde.ingen(), RepoRegelTolkning.Regelkilde.ingen(), null)));

        assertTrue(repoer.existsById(8_000_000_000L));
        assertEquals("navikt/test", repoer.findById(8_000_000_000L).orElseThrow().getFullName());
        final GHRepository utenId = GitHub.getMappingObjectReader().forType(GHRepository.class)
                .readValue(json.replace("\"id\":8000000000,", ""));
        assertThrows(IllegalArgumentException.class, () -> Repodata.fraGithub(utenId));
        assertEquals(1, repoer.count());
    }

    @Test
    void viser_full_kø_som_feil_og_unngår_umiddelbar_ny_kølegging() {
        when(kø.oppdater(regler)).thenReturn(KØ_FULL);

        regler.oppdaterVedBehov();
        assertEquals(RepoRulesOverview.ErrorEnum.QUEUE_FULL, regler.oversikt().getError());
        regler.oppdaterVedBehov();
        assertEquals(RepoRulesOverview.StatusEnum.FAILED, regler.oversikt().getStatus());
        verify(kø, times(1)).oppdater(regler);
    }

    @Test
    void utelater_arkiverte_og_fjerner_repoer_som_ikke_lenger_er_i_teamlisten() {
        lagreGammelOversikt();
        teamrepoer("[" + repo("aktiv", false) + "," + repo("arkiv", true) + "]");
        ubeskyttet("aktiv");

        regler.kjør(api);

        final RepoRulesOverview oversikt = regler.oversikt();
        assertEquals(List.of("navikt/aktiv"), oversikt.getRepos().stream()
                .map(RepoRulesRow::getRepository).toList());
        assertEquals(RepoRulesOverview.StatusEnum.READY, oversikt.getStatus());
        assertEquals(NÅ.atOffset(ZoneOffset.UTC), oversikt.getLastSuccess());
        server.verify(0, getRequestedFor(urlPathMatching("/repos/navikt/arkiv/.*")));
        assertTrue(repoer.existsById(3L));
        assertTrue(repoer.findById(4L).orElseThrow().getArchived());
    }

    @Test
    void importerer_bare_adminrepoer_og_skjuler_tidligere_importerte_gjesterepoer() {
        lagreGammelOversikt();
        teamrepoer("[" + repo("aktiv", false) + ","
                + repo("gammelt", false, "{\"admin\":false,\"pull\":true}") + ","
                + repo("skrivetilgang", false, "{\"admin\":false,\"pull\":true,\"push\":true}") + ","
                + repo("ukjent", false, null) + "]");
        ubeskyttet("aktiv");

        regler.kjør(api);

        assertEquals(RepoRulesOverview.StatusEnum.READY, regler.oversikt().getStatus());
        assertEquals(List.of("navikt/aktiv"), regler.oversikt().getRepos().stream()
                .map(RepoRulesRow::getRepository).toList());
        assertEquals(List.of("navikt/aktiv"), repooversikt.alleRepoer().stream()
                .map(Repo::getName).toList());
        assertEquals(NÅ.minusSeconds(3600), repoer.findById(3L).orElseThrow().getLastSeen());
        assertFalse(repoer.existsById(8L));
        assertFalse(repoer.existsById(9L));
        server.verify(0, getRequestedFor(urlPathMatching("/repos/navikt/(gammelt|skrivetilgang|ukjent)/.*")));
    }

    @Test
    void vellykket_tom_teamliste_er_ikke_en_innhentingsfeil() throws IOException {
        api.getOrganization("navikt");
        regler.kjør(api);

        assertEquals(RepoRulesOverview.StatusEnum.READY, regler.oversikt().getStatus());
        assertTrue(regler.oversikt().getRepos().isEmpty());
    }

    @Test
    void ikke_leder_returnerer_lagrede_data_uten_køfeil_og_kan_prøve_igjen_som_leder() {
        lagreGammelOversikt();
        when(kø.oppdater(regler)).thenReturn(IKKE_LEDER, KØLAGT);

        regler.oppdaterVedBehov();
        final RepoRulesOverview oversikt = regler.oversikt();

        assertEquals(RepoRulesOverview.StatusEnum.READY, oversikt.getStatus());
        assertNull(oversikt.getError());
        assertEquals(lagring.oversikt().getRepos(), oversikt.getRepos());
        regler.oppdaterVedBehov();
        assertEquals(RepoRulesOverview.StatusEnum.UPDATING, regler.oversikt().getStatus());
        verify(kø, times(2)).oppdater(regler);
    }

    @Test
    void avbrutt_kølagt_oppdatering_kan_kølegges_på_nytt() {
        regler.oppdaterVedBehov();

        regler.avbrutt();

        regler.oppdaterVedBehov();
        assertEquals(RepoRulesOverview.StatusEnum.UPDATING, regler.oversikt().getStatus());
        verify(kø, times(2)).oppdater(regler);
    }

    @Test
    void lesing_av_oversikten_kølegger_ikke_oppdatering_selv_om_data_mangler() {
        assertEquals(RepoRulesOverview.StatusEnum.PENDING, regler.oversikt().getStatus());
        assertEquals(RepoRulesOverview.StatusEnum.PENDING, regler.oversikt().getStatus());

        verifyNoInteractions(kø);
    }

    @Test
    void tapt_lederrolle_lagrer_ikke_innhentingsfeil() throws IOException {
        lagreGammelOversikt();
        final RepoRulesOverview før = lagring.oversikt();
        final GitHub avbruttApi = mock(GitHub.class);
        when(avbruttApi.getOrganization("navikt")).thenThrow(new CancellationException("Ikke leder"));

        assertThrows(CancellationException.class, () -> regler.kjør(avbruttApi));

        assertEquals(før, lagring.oversikt());
    }

    @Test
    void bevarer_tidligere_regeldata_ved_feil_i_repooppdagelsen() {
        lagreGammelOversikt();
        final List<RepoRulesRow> tidligere = lagring.oversikt().getRepos();
        server.stubFor(get(urlPathEqualTo("/orgs/navikt/teams/arbeidsforhold"))
                .willReturn(aResponse().withStatus(403).withBody("skal ikke lagres")));

        regler.kjør(api);

        assertEquals(tidligere, lagring.oversikt().getRepos());
        final RepoRulesOverview lagret = lagring.oversikt();
        assertEquals(NÅ.minusSeconds(3600).atOffset(ZoneOffset.UTC), lagret.getLastSuccess());
        assertEquals(NÅ.atOffset(ZoneOffset.UTC), lagret.getLastAttempt());
        assertEquals(RepoRulesOverview.ErrorEnum.ACCESS, lagret.getError());
        assertEquals(RepoRulesOverview.StatusEnum.FAILED, regler.oversikt().getStatus());
        assertEquals("navikt/gammelt", repooversikt.alleRepoer().getFirst().getName());
    }

    @Test
    void delvis_feil_blir_synlig_uten_å_påstå_at_repoet_er_ubeskyttet() {
        teamrepoer("[" + repo("aktiv", false) + "," + repo("utilgjengelig", false) + "]");
        ubeskyttet("aktiv");
        server.stubFor(get(urlPathMatching("/repos/navikt/utilgjengelig/.*"))
                .willReturn(aResponse().withStatus(403).withBody("privat responsinnhold")));

        regler.kjør(api);

        final RepoRulesOverview oversikt = regler.oversikt();
        assertEquals(RepoRulesOverview.StatusEnum.PARTIAL, oversikt.getStatus());
        final RepoRulesRow feil = oversikt.getRepos().get(1);
        assertEquals(RepoRulesRow.StatusEnum.FAILED, feil.getStatus());
        assertEquals(RepoRulesRow.ErrorEnum.ACCESS, feil.getError());
        assertTrue(feil.getValues().stream().filter(verdi -> verdi.getKey().equals("protection"))
                .allMatch(verdi -> verdi.getStatus()
                        == no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRuleValue.StatusEnum.UNKNOWN));
        assertTrue(feil.getValues().stream().noneMatch(verdi ->
                verdi.getValue() != null && verdi.getValue().contains("privat")));
    }

    @Test
    void viser_ruleset_når_klassisk_beskyttelse_returnerer_404() {
        teamrepoer("[" + repo("ruleset", false) + "]");
        beskyttet("ruleset");
        stub("/repos/navikt/ruleset/rules/branches/main",
                "[{\"type\":\"required_signatures\",\"ruleset_id\":1}]");
        server.stubFor(get(urlPathEqualTo("/repos/navikt/ruleset/branches/main/protection"))
                .willReturn(aResponse().withStatus(404)));

        regler.kjør(api);

        final RepoRulesRow rad = regler.oversikt().getRepos().getFirst();
        assertNull(rad.getError());
        assertEquals("Ruleset", rad.getValues().stream()
                .filter(verdi -> verdi.getKey().equals("protection"))
                .findFirst().orElseThrow().getValue());
        server.verify(0, getRequestedFor(urlPathEqualTo("/repos/navikt/ruleset/branches/main/protection/required_signatures")));
    }

    @Test
    void viser_ukjent_beskyttelse_når_klassisk_oppslag_returnerer_403() {
        teamrepoer("[" + repo("ruleset", false) + "]");
        beskyttet("ruleset");
        stub("/repos/navikt/ruleset/rules/branches/main",
                "[{\"type\":\"required_signatures\",\"ruleset_id\":1}]");
        server.stubFor(get(urlPathEqualTo("/repos/navikt/ruleset/branches/main/protection"))
                .willReturn(aResponse().withStatus(403)));

        regler.kjør(api);

        final RepoRulesRow rad = regler.oversikt().getRepos().getFirst();
        assertEquals(RepoRulesRow.ErrorEnum.ACCESS, rad.getError());
        assertEquals(no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRuleValue.StatusEnum.UNKNOWN,
                rad.getValues().stream().filter(verdi -> verdi.getKey().equals("protection"))
                        .findFirst().orElseThrow().getStatus());
    }

    @Test
    void logger_hvilke_oppslag_som_feilet_og_skiller_innhentingsfeil_fra_ufullstendige_data() {
        teamrepoer("[" + repo("aktiv", false) + "," + repo("ruleset", false)
                + "," + repo("utilgjengelig", false) + "]");
        ubeskyttet("aktiv");
        ubeskyttet("ruleset");
        stub("/repos/navikt/ruleset/rules/branches/main", "[{\"type\":\"required_signatures\",\"ruleset_id\":1}]");
        beskyttet("utilgjengelig");
        server.stubFor(get(urlPathEqualTo("/repos/navikt/utilgjengelig/rules/branches/main"))
                .willReturn(aResponse().withStatus(404).withBody("{}")));
        server.stubFor(get(urlPathEqualTo("/repos/navikt/utilgjengelig/branches/main/protection"))
                .willReturn(aResponse().withStatus(403).withBody("{}")));

        final Logger regelLogger = (Logger) LoggerFactory.getLogger(RepoRegler.class);
        final ListAppender<ILoggingEvent> logg = new ListAppender<>();
        logg.start();
        regelLogger.addAppender(logg);
        try {
            regler.kjør(api);
        } finally {
            regelLogger.detachAppender(logg);
            logg.stop();
        }

        final List<String> advarsler = logg.list.stream()
                .filter(hendelse -> hendelse.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
        assertEquals(List.of(
                "Repo-regler: Oppslag av ruleset-regler feilet for navikt/utilgjengelig (kategori NOT_FOUND, HTTP 404)",
                "Repo-regler: Oppslag av klassisk branch-beskyttelse feilet for navikt/utilgjengelig (kategori ACCESS, HTTP 403)"
        ), advarsler);
        assertTrue(logg.list.stream().anyMatch(hendelse -> hendelse.getLevel() == Level.INFO
                && hendelse.getFormattedMessage().equals("Repo-regler: undersøkte 3 repoer, 1 med komplette data, "
                        + "1 med innhentingsfeil, 1 med ufullstendige data uten innhentingsfeil")));
    }

    private void ubeskyttet(final String navn) {
        stub("/repos/navikt/" + navn + "/rules/branches/main", "[]");
        stub("/repos/navikt/" + navn + "/branches/main", "{\"name\":\"main\",\"protected\":false}");
    }

    private void beskyttet(final String navn) {
        stub("/repos/navikt/" + navn + "/branches/main", "{\"name\":\"main\",\"protected\":true,"
                + "\"protection_url\":\"" + server.baseUrl() + "/repos/navikt/" + navn
                + "/branches/main/protection\"}");
    }

    private void teamrepoer(final String json) {
        server.stubFor(get(urlPathEqualTo("/organizations/1/team/1/repos"))
                .willReturn(okJson(json)));
    }

    private void stub(final String sti, final String json) {
        server.stubFor(get(urlPathEqualTo(sti)).willReturn(okJson(json)));
    }

    private static String repo(final String navn, final boolean arkivert) {
        return repo(navn, arkivert, "{\"admin\":true,\"pull\":true,\"push\":true}");
    }

    private static String repo(final String navn, final boolean arkivert, final String tillatelser) {
        final long id = switch (navn) {
            case "aktiv" -> 1L;
            case "gammelt" -> 3L;
            case "arkiv" -> 4L;
            case "utilgjengelig" -> 6L;
            case "ruleset" -> 7L;
            case "skrivetilgang" -> 8L;
            case "ukjent" -> 9L;
            default -> throw new IllegalArgumentException("Ukjent testrepo");
        };
        return "{\"id\":" + id + ",\"name\":\"" + navn + "\",\"full_name\":\"navikt/" + navn
                + "\",\"clone_url\":\"https://github.com/navikt/" + navn + ".git"
                + "\",\"default_branch\":\"main\",\"archived\":" + arkivert
                + (tillatelser == null ? "" : ",\"permissions\":" + tillatelser) + "}";
    }

    private void lagreGammelOversikt() {
        lagring.lagre(NÅ.minusSeconds(3600),
                List.of(new Repodata(3L, "navikt/gammelt", "https://github.com/navikt/gammelt.git", "main", false)),
                List.of(new RepoRegelTolkning().rad("navikt/gammelt", "main",
                        RepoRegelTolkning.Regelkilde.ingen(), RepoRegelTolkning.Regelkilde.ingen(), null)));
    }
}
