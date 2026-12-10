package no.nav.teamarbeidsforhold.githubapp.components;

import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRuleValue;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesColumn;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesRow;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHBranchProtection;
import org.kohsuke.github.GHRepositoryRule;
import org.kohsuke.github.GitHub;

import java.io.IOException;
import java.util.List;

import static no.nav.teamarbeidsforhold.githubapp.components.RepoRegelTolkning.Regelkilde;
import static no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRuleValue.StatusEnum.*;
import static org.junit.jupiter.api.Assertions.*;

class RepoRegelTolkningTest {
    private final RepoRegelTolkning tolkning = new RepoRegelTolkning();
    private static final String CLASSIC = """
            {
              "required_pull_request_reviews": {
                "required_approving_review_count": 1,
                "dismiss_stale_reviews": true,
                "require_last_push_approval": false,
                "require_code_owner_reviews": true
              },
              "required_status_checks": {
                "strict": true,
                "checks": [{"context": "build", "app_id": 42}, {"context": "test", "app_id": -1}]
              },
              "required_conversation_resolution": {"enabled": true},
              "required_linear_history": {"enabled": true},
              "allow_force_pushes": {"enabled": false},
              "allow_deletions": {"enabled": false},
              "enforce_admins": {"enabled": true}
            }
            """;
    private static final String RULESET = """
            [
              {"type": "pull_request", "ruleset_id": 1, "ruleset_source_type": "Repository",
                "parameters": {
                  "required_approving_review_count": 1,
                  "dismiss_stale_reviews_on_push": true,
                  "require_last_push_approval": false,
                  "require_code_owner_review": true,
                  "required_review_thread_resolution": true
                }},
              {"type": "required_status_checks", "ruleset_id": 1, "parameters": {
                "strict_required_status_checks_policy": true,
                "required_status_checks": [
                  {"context": "test", "integration_id": null},
                  {"context": "build", "integration_id": 42}
                ]
              }},
              {"type": "required_linear_history", "ruleset_id": 1},
              {"type": "required_signatures", "ruleset_id": 1},
              {"type": "non_fast_forward", "ruleset_id": 1},
              {"type": "deletion", "ruleset_id": 1}
            ]
            """;

    @Test
    void sammenligner_entydige_krav_på_tvers_av_classic_og_rulesets() throws IOException {
        final RepoRulesRow classic = rad("navikt/classic", "main", classic(CLASSIC, true), Regelkilde.ingen());
        final RepoRulesRow ruleset = rad("navikt/ruleset", "main", Regelkilde.ingen(), rulesets(RULESET));

        for (final String nøkkel : List.of("pullRequest", "approvals", "dismissStale", "lastPush", "codeOwners",
                "statusChecks", "upToDate", "conversations", "linearHistory", "signatures", "forcePush", "deletion")) {
            assertEquals(verdi(classic, nøkkel), verdi(ruleset, nøkkel), nøkkel);
        }
        assertEquals(List.of("protection", "adminBypass", "otherRules"), kolonner(classic, ruleset));
    }

    @Test
    void skiller_forkasting_av_godkjenninger_fra_godkjenning_av_siste_push() throws IOException {
        final RepoRulesRow første = rad("navikt/a", "main", Regelkilde.ingen(), rulesets(RULESET));
        final RepoRulesRow andre = rad("navikt/b", "main", Regelkilde.ingen(), rulesets(RULESET
                .replace("\"dismiss_stale_reviews_on_push\": true", "\"dismiss_stale_reviews_on_push\": false")
                .replace("\"require_last_push_approval\": false", "\"require_last_push_approval\": true")));

        assertEquals(List.of("dismissStale", "lastPush"), kolonner(første, andre));
        assertEquals("Ja", verdi(første, "dismissStale").getValue());
        assertEquals("Nei", verdi(første, "lastPush").getValue());
    }

    @Test
    void skjuler_like_kolonner_uten_valg_og_sammenligner_branch_navn() {
        final RepoRulesRow første = rad("navikt/a", "main", Regelkilde.ingen(), Regelkilde.ingen());
        final RepoRulesRow andre = rad("navikt/b", "master", Regelkilde.ingen(), Regelkilde.ingen());

        assertEquals(List.of("branch"), kolonner(første, andre));
        assertTrue(tolkning.ulikeKolonner(List.of(første, første)).isEmpty());
        assertTrue(tolkning.ulikeKolonner(List.of(første)).isEmpty());
        assertTrue(tolkning.ulikeKolonner(List.of()).isEmpty());
    }

    @Test
    void kombinerer_kjente_krav_med_strengeste_antall_og_begge_godkjenningsregler() throws IOException {
        final Regelkilde ruleset = rulesets(RULESET
                .replace("\"required_approving_review_count\": 1", "\"required_approving_review_count\": 2")
                .replace("\"dismiss_stale_reviews_on_push\": true", "\"dismiss_stale_reviews_on_push\": false")
                .replace("\"require_last_push_approval\": false", "\"require_last_push_approval\": true"));
        final RepoRulesRow rad = rad("navikt/a", "main", classic(CLASSIC, false), ruleset);

        assertEquals("Classic og ruleset", verdi(rad, "protection").getValue());
        assertEquals("2", verdi(rad, "approvals").getValue());
        assertEquals("Ja", verdi(rad, "dismissStale").getValue());
        assertEquals("Ja", verdi(rad, "lastPush").getValue());
        assertEquals("Ja", verdi(rad, "signatures").getValue());
        assertEquals(UNKNOWN, verdi(rad, "bypass").getStatus());
    }

    @Test
    void bevarer_sjekknavn_og_appbinding_men_ignorerer_rekkefølge() throws IOException {
        final RepoRulesRow første = rad("navikt/a", "main", classic(CLASSIC, true), Regelkilde.ingen());
        final RepoRulesRow samme = rad("navikt/b", "main", classic(CLASSIC.replace(
                "{\"context\": \"build\", \"app_id\": 42}, {\"context\": \"test\", \"app_id\": -1}",
                "{\"context\": \"test\", \"app_id\": null}, {\"context\": \"build\", \"app_id\": 42}"), true),
                Regelkilde.ingen());
        final RepoRulesRow annenApp = rad("navikt/c", "main",
                classic(CLASSIC.replace("\"app_id\": 42", "\"app_id\": 43"), true), Regelkilde.ingen());
        final RepoRulesRow annetNavn = rad("navikt/d", "main",
                classic(CLASSIC.replace("\"build\"", "\"compile\""), true), Regelkilde.ingen());

        assertTrue(kolonner(første, samme).isEmpty());
        assertEquals(List.of("statusChecks"), kolonner(første, annenApp));
        assertEquals(List.of("statusChecks"), kolonner(første, annetNavn));
    }

    @Test
    void slår_sammen_påkrevde_sjekker_uten_å_miste_en_kilde() throws IOException {
        final RepoRulesRow rad = rad("navikt/a", "main", classic(CLASSIC, true),
                rulesets(RULESET.replace("\"test\"", "\"lint\"")));

        assertEquals("build [app: 42]\nlint [app: alle]\ntest [app: alle]",
                verdi(rad, "statusChecks").getValue());
    }

    @Test
    void sjekknavn_uten_appinformasjon_blir_ukjent_ikke_ubundet() throws IOException {
        final RepoRulesRow rad = rad("navikt/a", "main", classic("""
                {"required_status_checks":{"strict":true,"checks":[],"contexts":["build"]}}
                """, false), Regelkilde.ingen());

        assertEquals(UNKNOWN, verdi(rad, "statusChecks").getStatus());
        assertEquals("Ja", verdi(rad, "upToDate").getValue());
    }

    @Test
    void manglende_parametre_og_bypass_blir_ukjent_ikke_nei() throws IOException {
        final RepoRulesRow rad = rad("navikt/a", "main", Regelkilde.ingen(), rulesets("""
                [{"type":"pull_request","parameters":{"required_approving_review_count":1}}]
                """));

        assertEquals("Ja", verdi(rad, "pullRequest").getValue());
        assertEquals(UNKNOWN, verdi(rad, "dismissStale").getStatus());
        assertEquals(UNKNOWN, verdi(rad, "bypass").getStatus());
        assertEquals(RepoRulesRow.StatusEnum.PARTIAL, rad.getStatus());
    }

    @Test
    void ukjente_kilder_ser_ikke_ut_som_ubeskyttede_repoer() {
        final RepoRulesRow ukjent = tolkning.rad("navikt/a", "main", Regelkilde.ukjent(),
                Regelkilde.ukjent(), RepoRulesRow.ErrorEnum.ACCESS);
        final RepoRulesRow ubeskyttet = rad("navikt/b", "main", Regelkilde.ingen(), Regelkilde.ingen());

        assertEquals(UNKNOWN, verdi(ukjent, "protection").getStatus());
        assertEquals(UNKNOWN, verdi(ukjent, "pullRequest").getStatus());
        assertEquals(RepoRulesRow.StatusEnum.FAILED, ukjent.getStatus());
        assertTrue(kolonner(ukjent, ubeskyttet).contains("pullRequest"));
        assertTrue(kolonner(ukjent, ukjent).isEmpty());
        assertNotEquals(RepoRulesRow.StatusEnum.READY, ukjent.getStatus());
    }

    @Test
    void markerer_regler_uten_entydig_tolkning_og_ukjente_regeltyper() throws IOException {
        final RepoRulesRow mønster = rad("navikt/a", "main", Regelkilde.ingen(), rulesets("""
                [{"type":"commit_message_pattern","parameters":{"pattern":"test"}}]
                """));
        final RepoRulesRow ukjent = rad("navikt/b", "main", Regelkilde.ingen(), rulesets("""
                [{"type":"regel_som_biblioteket_ikke_kjenner"}]
                """));

        assertEquals(NOT_COMPARABLE, verdi(mønster, "otherRules").getStatus());
        assertEquals(RepoRulesRow.StatusEnum.PARTIAL, mønster.getStatus());
        assertEquals(NOT_COMPARABLE, verdi(ukjent, "pullRequest").getStatus());
    }

    @Test
    void ulike_ikke_sammenlignbare_detaljer_blir_ikke_regnet_som_regelavvik() throws IOException {
        final RepoRulesRow første = rad("navikt/a", "main", Regelkilde.ingen(), rulesets("""
                [{"type":"commit_message_pattern","parameters":{"pattern":"test"}}]
                """));
        final RepoRulesRow andre = rad("navikt/b", "main", Regelkilde.ingen(), rulesets("""
                [{"type":"branch_name_pattern","parameters":{"pattern":"main"}}]
                """));

        assertTrue(kolonner(første, andre).isEmpty());
        assertEquals(NOT_COMPARABLE, verdi(første, "otherRules").getStatus());
        assertEquals(NOT_COMPARABLE, verdi(andre, "otherRules").getStatus());
    }

    @Test
    void nyere_pr_krav_blir_ikke_presentert_som_fullstendig_sammenlignet() throws IOException {
        final RepoRulesRow rad = rad("navikt/a", "main", Regelkilde.ingen(), rulesets(RULESET));

        assertEquals(NOT_COMPARABLE, verdi(rad, "otherRules").getStatus());
        assertEquals(RepoRulesRow.StatusEnum.PARTIAL, rad.getStatus());
    }

    @Test
    void avviser_ugyldige_antall_og_sjekknavn_fremfor_å_lage_falsk_enighet() {
        assertThrows(IllegalArgumentException.class, () -> rulesets(RULESET
                .replace("\"required_approving_review_count\": 1", "\"required_approving_review_count\": -1")));
        assertThrows(IllegalArgumentException.class, () -> classic(CLASSIC
                .replace("\"build\"", "\"build\\ntest\""), true));
    }

    private Regelkilde classic(final String json, final Boolean signaturkrav) throws IOException {
        return tolkning.classic(GitHub.getMappingObjectReader().forType(GHBranchProtection.class).readValue(json),
                signaturkrav);
    }

    private Regelkilde rulesets(final String json) throws IOException {
        final GHRepositoryRule[] regler = GitHub.getMappingObjectReader()
                .forType(GHRepositoryRule[].class).readValue(json);
        return tolkning.rulesets(List.of(regler));
    }

    private RepoRulesRow rad(final String navn, final String branch, final Regelkilde classic,
                             final Regelkilde rulesets) {
        return tolkning.rad(navn, branch, classic, rulesets, null);
    }

    private List<String> kolonner(final RepoRulesRow... repoer) {
        return tolkning.ulikeKolonner(List.of(repoer)).stream().map(RepoRulesColumn::getKey).toList();
    }

    private static RepoRuleValue verdi(final RepoRulesRow rad, final String nøkkel) {
        return rad.getValues().stream().filter(verdi -> verdi.getKey().equals(nøkkel)).findFirst().orElseThrow();
    }
}
