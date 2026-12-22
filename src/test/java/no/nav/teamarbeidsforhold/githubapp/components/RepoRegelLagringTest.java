package no.nav.teamarbeidsforhold.githubapp.components;

import jakarta.persistence.EntityManager;
import no.nav.teamarbeidsforhold.githubapp.components.RepoSynkronisering.Repodata;
import no.nav.teamarbeidsforhold.githubapp.entity.Pom;
import no.nav.teamarbeidsforhold.githubapp.entity.PomId;
import no.nav.teamarbeidsforhold.githubapp.entity.Repo;
import no.nav.teamarbeidsforhold.githubapp.entity.RepoRegelInnhenting;
import no.nav.teamarbeidsforhold.githubapp.entity.WorkloadRepo;
import no.nav.teamarbeidsforhold.githubapp.entity.WorkloadRepoId;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringsbestilling;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesColumn;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesOverview;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesRow;
import no.nav.teamarbeidsforhold.githubapp.repository.DeploymentRepository;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRegelInnhentingRepository;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRegeldataRepository;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GitHub;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
import java.util.UUID;

import static no.nav.teamarbeidsforhold.githubapp.components.RepoRegelTolkning.Regelkilde.ingen;
import static no.nav.teamarbeidsforhold.githubapp.generert.modell.GithubOppdateringstype.REPOOVERSIKT;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DataJpaTest
@Import({RepoRegelLagring.class, RepoSynkronisering.class, RepoRegelTolkning.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RepoRegelLagringTest {
    private static final Instant FØR = Instant.parse("2026-12-04T10:00:00Z");
    private static final Instant NÅ = FØR.plusSeconds(3600);
    @Autowired
    private RepoRegelLagring lagring;
    @Autowired
    private RepoSynkronisering synkronisering;
    @Autowired
    private RepoRepository repoer;
    @Autowired
    private RepoRegeldataRepository regeldata;
    @MockitoSpyBean
    private RepoRegelInnhentingRepository innhentinger;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private EntityManager entityManager;
    private final RepoRegelTolkning tolkning = new RepoRegelTolkning();

    @BeforeEach
    void tøm_regeldata() {
        new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
            regeldata.deleteAll();
            innhentinger.deleteAll();
            jdbc.update("delete from pom");
            jdbc.update("delete from workload_repo");
            jdbc.update("delete from workload");
            repoer.deleteAll();
        });
    }

    @Test
    void håndhever_fremmednøkler_og_bevarer_reporaden_når_regeldata_fjernes() {
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into repo_rule_data (repo_id, status) values (?, ?)", 99L, "READY"));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "insert into repo_rule_value (repo_id, rule_key, status) values (?, ?, ?)",
                99L, "branch", "KNOWN"));
        lagre("navikt/aktiv", "main", FØR);

        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("delete from repo where id = ?", repoId("navikt/aktiv")));

        lagring.lagre(NÅ, List.of(), List.of());

        assertTrue(lagring.oversikt().getRepos().isEmpty());
        assertTrue(repoer.existsById(repoId("navikt/aktiv")));
        assertEquals(0, jdbc.queryForObject("select count(*) from repo_rule_value", Integer.class));
    }

    @Test
    void oppdaterer_metadata_og_beregner_avvik_fra_lagrede_verdier() {
        lagre("navikt/aktiv", "main", FØR);
        final Repo gammel = repoer.findById(repoId("navikt/aktiv")).orElseThrow();
        gammel.setCloneUrl("https://github.com/navikt/utdatert.git");
        repoer.saveAndFlush(gammel);

        lagring.lagre(NÅ, List.of(metadata("navikt/aktiv", "master", false),
                        metadata("navikt/annet", "main", false)),
                List.of(rad("navikt/aktiv", "master"), rad("navikt/annet", "main")));

        final Repo oppdatert = repoer.findById(repoId("navikt/aktiv")).orElseThrow();
        assertEquals("https://github.com/navikt/aktiv.git", oppdatert.getCloneUrl());
        assertEquals("master", oppdatert.getDefaultBranch());
        assertEquals(false, oppdatert.getArchived());
        assertEquals(NÅ, oppdatert.getLastSeen());
        assertEquals(List.of("branch"), lagring.oversikt().getColumns().stream()
                .map(RepoRulesColumn::getKey).toList());
        jdbc.update("update repo_rule_value set rule_value = ? where rule_key = ?", "main", "branch");
        assertTrue(lagring.oversikt().getColumns().isEmpty());
    }

    @Test
    void ny_id_er_nytt_repo_og_arkiverte_og_forsvunne_fjernes_bare_fra_sammenligningen() {
        lagring.lagre(FØR, List.of(metadata("navikt/gammelt", "main", false),
                        metadata("navikt/arkiv", "main", false)),
                List.of(rad("navikt/gammelt", "main"), rad("navikt/arkiv", "main")));

        lagring.lagre(NÅ, List.of(metadata("navikt/nytt", "main", false),
                        metadata("navikt/arkiv", "main", true)), List.of(rad("navikt/nytt", "main")));

        assertEquals(List.of("navikt/nytt"), lagring.oversikt().getRepos().stream()
                .map(RepoRulesRow::getRepository).toList());
        assertTrue(repoer.existsById(repoId("navikt/gammelt")));
        assertEquals(FØR, repoer.findById(repoId("navikt/gammelt")).orElseThrow().getLastSeen());
        assertTrue(repoer.findById(repoId("navikt/arkiv")).orElseThrow().getArchived());
        assertEquals(NÅ, repoer.findById(repoId("navikt/nytt")).orElseThrow().getLastSeen());
    }

    @Test
    void repo_arkivert_av_felles_synkronisering_vises_ikke_i_en_gammel_regeloversikt() {
        lagre("navikt/aktiv", "main", FØR);

        new TransactionTemplate(transactionManager).executeWithoutResult(_ ->
                synkronisering.synkroniser(List.of(metadata("navikt/aktiv", "main", true)), NÅ));

        assertTrue(lagring.oversikt().getRepos().isEmpty());
        assertTrue(repoer.existsById(repoId("navikt/aktiv")));
    }

    @Test
    void feil_etter_reposynkronisering_ruller_tilbake_uten_å_skade_køens_ytre_transaksjon() {
        lagre("navikt/aktiv", "main", FØR);
        final List<RepoRulesRow> tidligere = lagring.oversikt().getRepos();
        doThrow(new DataIntegrityViolationException("skal ikke lagres"))
                .when(innhentinger).save(any(RepoRegelInnhenting.class));

        new TransactionTemplate(transactionManager).executeWithoutResult(ytre -> {
            assertThrows(DataIntegrityViolationException.class, () -> lagring.lagre(NÅ,
                    List.of(metadata("navikt/aktiv", "master", false), metadata("navikt/nytt", "main", false)),
                    List.of(rad("navikt/aktiv", "master"), rad("navikt/nytt", "main"))));
            reset(innhentinger);
            lagring.registrerFeil(NÅ, RepoRulesOverview.ErrorEnum.UPSTREAM);
            assertFalse(ytre.isRollbackOnly());
        });

        final RepoRulesOverview etterFeil = lagring.oversikt();
        assertEquals(tidligere, etterFeil.getRepos());
        assertEquals(RepoRulesOverview.StatusEnum.FAILED, etterFeil.getStatus());
        assertEquals(FØR, etterFeil.getLastSuccess().toInstant());
        assertEquals(NÅ, etterFeil.getLastAttempt().toInstant());
        assertEquals("main", repoer.findById(repoId("navikt/aktiv")).orElseThrow().getDefaultBranch());
        assertEquals(FØR, repoer.findById(repoId("navikt/aktiv")).orElseThrow().getLastSeen());
        assertFalse(repoer.existsById(repoId("navikt/nytt")));

        lagre("navikt/aktiv", "master", NÅ.plusSeconds(1));
        assertEquals(RepoRulesOverview.StatusEnum.READY, lagring.oversikt().getStatus());
        assertEquals("master", repoer.findById(repoId("navikt/aktiv")).orElseThrow().getDefaultBranch());
    }

    @Test
    void avbrutt_køtransaksjon_publiserer_ikke_repoer_eller_regler() {
        lagre("navikt/aktiv", "main", FØR);

        new TransactionTemplate(transactionManager).executeWithoutResult(transaksjon -> {
            lagring.lagreMedKjørelås(NÅ, List.of(metadata("navikt/nytt", "main", false)),
                    List.of(rad("navikt/nytt", "main")));
            transaksjon.setRollbackOnly();
        });

        assertFalse(repoer.existsById(repoId("navikt/nytt")));
        assertEquals(List.of("navikt/aktiv"), lagring.oversikt().getRepos().stream()
                .map(RepoRulesRow::getRepository).toList());
        assertEquals(FØR, lagring.oversikt().getLastSuccess().toInstant());
    }

    @Test
    void ugyldige_eller_ufullstendige_regelrader_erstatter_ikke_lagrede_data() {
        lagre("navikt/aktiv", "main", FØR);
        final List<RepoRulesRow> tidligere = lagring.oversikt().getRepos();

        assertThrows(IllegalArgumentException.class, () -> lagring.lagre(NÅ,
                List.of(metadata("navikt/nytt", "main", false)), List.of(rad("navikt/aktiv", "main"))));
        assertThrows(IllegalArgumentException.class, () -> lagring.lagre(NÅ,
                List.of(metadata("navikt/aktiv", "main", false)),
                List.of(new RepoRulesRow("navikt/aktiv", RepoRulesRow.StatusEnum.READY, List.of()))));

        assertEquals(tidligere, lagring.oversikt().getRepos());
        assertFalse(repoer.existsById(repoId("navikt/nytt")));
    }

    @Test
    void innhentingsfeil_lagrer_feilkategori_og_bevarer_regeldata() throws IOException {
        lagre("navikt/aktiv", "main", FØR);
        final List<RepoRulesRow> tidligere = lagring.oversikt().getRepos();
        final GitHub api = mock(GitHub.class);
        when(api.getOrganization("navikt")).thenThrow(new IOException("rå respons skal ikke lagres"));
        final RepoRegler oppdatering = new RepoRegler(lagring, Optional.empty(), Optional.empty(), tolkning,
                Clock.fixed(NÅ, ZoneOffset.UTC));

        assertDoesNotThrow(() -> oppdatering.kjør(api));

        final RepoRulesOverview oversikt = oppdatering.oversikt();
        assertEquals(tidligere, oversikt.getRepos());
        assertEquals(RepoRulesOverview.ErrorEnum.UPSTREAM, oversikt.getError());
        assertEquals(RepoRulesOverview.StatusEnum.FAILED, oversikt.getStatus());
        assertEquals(FØR, oversikt.getLastSuccess().toInstant());
    }

    @Test
    void manuell_bestilling_overstyrer_intervallet_og_får_feilstatus_uten_å_miste_tidligere_regeldata() throws IOException {
        lagre("navikt/aktiv", "main", NÅ);
        final GithubBestillinger bestillinger = mock(GithubBestillinger.class);
        final GithubOppdateringsbestilling bestilling = new GithubOppdateringsbestilling(
                UUID.randomUUID(), REPOOVERSIKT, GithubOppdateringsbestilling.StatusEnum.RUNNING,
                NÅ.atOffset(ZoneOffset.UTC), NÅ.atOffset(ZoneOffset.UTC), 1);
        final GithubOppdateringsKø kø = mock(GithubOppdateringsKø.class);
        final GitHub api = mock(GitHub.class);
        final RepoRegler oppdatering = new RepoRegler(lagring, Optional.of(kø), Optional.of(bestillinger),
                tolkning, Clock.fixed(NÅ, ZoneOffset.UTC));
        when(bestillinger.harAktivBestilling(REPOOVERSIKT)).thenReturn(true);
        when(bestillinger.startNesteUnderKjørelås(REPOOVERSIKT)).thenReturn(Optional.of(bestilling));
        when(kø.oppdater(oppdatering)).thenReturn(GithubOppdateringsKø.Resultat.KØLAGT);
        when(api.getOrganization("navikt")).thenThrow(new IOException("Rå GitHub-respons"));

        oppdatering.oppdaterVedBehov();
        verify(kø).oppdater(oppdatering);
        new TransactionTemplate(transactionManager).executeWithoutResult(_ -> oppdatering.kjør(api));

        verify(bestillinger).fullfør(bestilling, GithubOppdateringsbestilling.StatusEnum.FAILED,
                GithubOppdateringsbestilling.FeilEnum.UPSTREAM);
        assertEquals(1, lagring.oversikt().getRepos().size());
    }

    @Test
    void feil_i_statuslagring_vises_uten_å_slippe_exception_til_køen() throws IOException {
        lagre("navikt/aktiv", "main", FØR);
        final GitHub api = mock(GitHub.class);
        when(api.getOrganization("navikt")).thenThrow(new IOException("rå respons skal ikke logges"));
        final RepoRegler oppdatering = new RepoRegler(lagring, Optional.empty(), Optional.empty(), tolkning,
                Clock.fixed(NÅ, ZoneOffset.UTC));
        doThrow(new DataIntegrityViolationException("SQL skal ikke logges"))
                .when(innhentinger).save(any(RepoRegelInnhenting.class));

        assertDoesNotThrow(() -> new TransactionTemplate(transactionManager).executeWithoutResult(ytre -> {
            oppdatering.kjør(api);
            assertFalse(ytre.isRollbackOnly());
        }));

        assertEquals(RepoRulesOverview.StatusEnum.FAILED, oppdatering.oversikt().getStatus());
        assertEquals(RepoRulesOverview.ErrorEnum.UPSTREAM, oppdatering.oversikt().getError());
        assertEquals(FØR, lagring.oversikt().getLastAttempt().toInstant());
        assertEquals(1, lagring.oversikt().getRepos().size());
    }

    @Test
    void navnebytte_beholder_repo_id_pom_workloadkoblinger_og_regeldata() {
        lagre("navikt/aktiv", "main", FØR);
        final long id = repoId("navikt/aktiv");
        jdbc.update("insert into pom (repo_id, path_in_repo) values (?, ?)", id, "pom.xml");
        jdbc.update("insert into workload (name) values (?)", "test-app");
        jdbc.update("insert into workload_repo (workload_name, repo_id) values (?, ?)", "test-app", id);

        lagring.lagre(NÅ, List.of(metadata(id, "navikt/renamed", "main", false)),
                List.of(rad("navikt/renamed", "main")));

        assertEquals(1, repoer.count());
        assertEquals("navikt/renamed", repoer.findById(id).orElseThrow().getFullName());
        assertEquals("https://github.com/navikt/renamed.git", repoer.findById(id).orElseThrow().getCloneUrl());
        assertEquals(id, regeldata.findAll().getFirst().getRepoId());
        assertEquals("navikt/renamed", lagring.oversikt().getRepos().getFirst().getRepository());
        new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
            final PomId pomId = new PomId();
            pomId.setRepoId(id);
            pomId.setPathInRepo("pom.xml");
            assertEquals("navikt/renamed", entityManager.find(Pom.class, pomId).getRepo().getFullName());
            final WorkloadRepoId koblingId = new WorkloadRepoId();
            koblingId.setRepoId(id);
            koblingId.setWorkloadName("test-app");
            assertEquals("navikt/renamed", entityManager.find(WorkloadRepo.class, koblingId).getRepo().getFullName());
        });
    }

    @Test
    void gjenbrukt_navn_får_ny_id_uten_å_overta_gamle_koblinger() {
        lagre("navikt/aktiv", "main", FØR);
        final long gammelId = repoId("navikt/aktiv");
        final long nyId = 8_000_000_000L;
        jdbc.update("insert into pom (repo_id, path_in_repo) values (?, ?)", gammelId, "pom.xml");

        lagring.lagre(NÅ, List.of(metadata(nyId, "navikt/aktiv", "main", false)),
                List.of(rad("navikt/aktiv", "main")));

        assertEquals(2, repoer.count());
        assertNull(repoer.findById(gammelId).orElseThrow().getFullName());
        assertEquals("navikt/aktiv", repoer.findById(nyId).orElseThrow().getFullName());
        assertEquals(gammelId, jdbc.queryForObject("select repo_id from pom", Long.class));
        assertEquals(nyId, regeldata.findAll().getFirst().getRepoId());
        final Lagring repooversikt = new Lagring(repoer, mock(DeploymentRepository.class));
        assertEquals(1, repooversikt.alleRepoer().size());
        assertEquals("navikt/aktiv", lagring.oversikt().getRepos().getFirst().getRepository());
    }

    @Test
    void to_repoer_kan_bytte_navn_i_samme_transaksjon() {
        lagring.lagre(FØR, List.of(metadata("navikt/aktiv", "main", false),
                        metadata("navikt/annet", "main", false)),
                List.of(rad("navikt/aktiv", "main"), rad("navikt/annet", "main")));

        lagring.lagre(NÅ, List.of(metadata(repoId("navikt/aktiv"), "navikt/annet", "main", false),
                        metadata(repoId("navikt/annet"), "navikt/aktiv", "main", false)),
                List.of(rad("navikt/aktiv", "main"), rad("navikt/annet", "main")));

        assertEquals("navikt/annet", repoer.findById(repoId("navikt/aktiv")).orElseThrow().getFullName());
        assertEquals("navikt/aktiv", repoer.findById(repoId("navikt/annet")).orElseThrow().getFullName());
        assertEquals(2, repoer.count());
        assertEquals(2, regeldata.count());
    }

    @Test
    void ugyldige_eller_dupliserte_identiteter_endrer_ikke_lagrede_data() {
        lagre("navikt/aktiv", "main", FØR);
        final List<RepoRulesRow> tidligere = lagring.oversikt().getRepos();
        assertThrows(IllegalArgumentException.class, () -> metadata(0, "navikt/aktiv", "main", false));
        assertThrows(IllegalArgumentException.class, () -> metadata(-1, "navikt/aktiv", "main", false));
        assertThrows(IllegalArgumentException.class, () -> lagring.lagre(NÅ,
                List.of(metadata(1, "navikt/aktiv", "main", false),
                        metadata(1, "navikt/annet", "main", false)),
                List.of(rad("navikt/aktiv", "main"), rad("navikt/annet", "main"))));
        assertThrows(IllegalArgumentException.class, () -> lagring.lagre(NÅ,
                List.of(metadata(1, "navikt/aktiv", "main", false),
                        metadata(2, "navikt/aktiv", "main", false)),
                List.of(rad("navikt/aktiv", "main"))));

        assertEquals(tidligere, lagring.oversikt().getRepos());
        assertEquals(FØR, repoer.findById(repoId("navikt/aktiv")).orElseThrow().getLastSeen());
        assertEquals(1, repoer.count());
    }

    @Test
    void feil_etter_navnegjenbruk_ruller_tilbake_frigitt_navn_og_bevarer_koblinger() {
        lagre("navikt/aktiv", "main", FØR);
        final long gammelId = repoId("navikt/aktiv");
        jdbc.update("insert into pom (repo_id, path_in_repo) values (?, ?)", gammelId, "pom.xml");
        doThrow(new DataIntegrityViolationException("skal ikke lagres"))
                .when(innhentinger).save(any(RepoRegelInnhenting.class));

        assertThrows(DataIntegrityViolationException.class, () -> lagring.lagre(NÅ,
                List.of(metadata(99, "navikt/aktiv", "main", false)), List.of(rad("navikt/aktiv", "main"))));

        assertEquals("navikt/aktiv", repoer.findById(gammelId).orElseThrow().getFullName());
        assertFalse(repoer.existsById(99L));
        assertEquals(gammelId, jdbc.queryForObject("select repo_id from pom", Long.class));
        assertEquals(gammelId, regeldata.findAll().getFirst().getRepoId());
    }

    private void lagre(final String navn, final String branch, final Instant tidspunkt) {
        lagring.lagre(tidspunkt, List.of(metadata(navn, branch, false)), List.of(rad(navn, branch)));
    }

    private RepoRulesRow rad(final String navn, final String branch) {
        return tolkning.rad(navn, branch, ingen(), ingen(), null);
    }

    private static Repodata metadata(final String navn, final String branch, final boolean arkivert) {
        return metadata(repoId(navn), navn, branch, arkivert);
    }

    private static Repodata metadata(final long id, final String navn, final String branch, final boolean arkivert) {
        return new Repodata(id, navn, "https://github.com/" + navn + ".git", branch, arkivert);
    }

    private static long repoId(final String navn) {
        return switch (navn) {
            case "navikt/aktiv" -> 1L;
            case "navikt/annet" -> 2L;
            case "navikt/gammelt" -> 3L;
            case "navikt/arkiv" -> 4L;
            case "navikt/nytt" -> 5L;
            default -> throw new IllegalArgumentException("Ukjent testrepo");
        };
    }
}
