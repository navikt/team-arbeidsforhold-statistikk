package no.nav.teamarbeidsforhold.githubapp.components;

import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRuleValue;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesColumn;
import no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRulesRow;
import org.kohsuke.github.GHBranchProtection;
import org.kohsuke.github.GHRepositoryRule;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import static no.nav.teamarbeidsforhold.githubapp.generert.modell.RepoRuleValue.StatusEnum.*;
import static org.kohsuke.github.GHRepositoryRule.Parameters.*;

@Component
public final class RepoRegelTolkning {
    private static final List<RepoRulesColumn> KOLONNER = List.of(
            new RepoRulesColumn("branch", "Default branch"),
            new RepoRulesColumn("protection", "Beskyttelse"),
            new RepoRulesColumn("pullRequest", "PR kreves"),
            new RepoRulesColumn("approvals", "Antall godkjenninger"),
            new RepoRulesColumn("dismissStale", "Godkjenninger forkastes ved nye commits"),
            new RepoRulesColumn("lastPush", "Siste push må godkjennes av en annen"),
            new RepoRulesColumn("codeOwners", "Code owner-godkjenning"),
            new RepoRulesColumn("statusChecks", "Påkrevde sjekker"),
            new RepoRulesColumn("upToDate", "Branch må være oppdatert"),
            new RepoRulesColumn("conversations", "Samtaler må være løst"),
            new RepoRulesColumn("linearHistory", "Lineær historikk"),
            new RepoRulesColumn("signatures", "Signerte commits"),
            new RepoRulesColumn("forcePush", "Force push tillatt"),
            new RepoRulesColumn("deletion", "Sletting tillatt"),
            new RepoRulesColumn("adminBypass", "Administratorer unntatt"),
            new RepoRulesColumn("bypass", "Andre overstyringsunntak"),
            new RepoRulesColumn("otherRules", "Regler uten entydig sammenligning"));

    public record Regelkilde(boolean kjent, boolean finnes, Map<String, RepoRuleValue> verdier) {
        public static Regelkilde ukjent() {
            return new Regelkilde(false, false, Map.of());
        }

        public static Regelkilde ingen() {
            return new Regelkilde(true, false, grunnverdier());
        }
    }

    public Regelkilde classic(final GHBranchProtection protection, final Boolean signaturkrav) {
        final Map<String, RepoRuleValue> verdier = grunnverdier();
        final GHBranchProtection.RequiredReviews reviews = protection.getRequiredReviews();
        sett(verdier, "pullRequest", reviews != null);
        if (reviews != null) {
            sett(verdier, "approvals", reviews.getRequiredReviewers());
            sett(verdier, "dismissStale", reviews.isDismissStaleReviews());
            sett(verdier, "lastPush", reviews.isRequireLastPushApproval());
            sett(verdier, "codeOwners", reviews.isRequireCodeOwnerReviews());
        }
        final GHBranchProtection.RequiredStatusChecks checks = protection.getRequiredStatusChecks();
        if (checks != null) {
            final TreeSet<String> navn = new TreeSet<>();
            if (checks.getChecks() != null && !checks.getChecks().isEmpty()) {
                for (final GHBranchProtection.Check check : checks.getChecks()) {
                    navn.add(sjekknavn(check.getContext(), check.getAppId()));
                }
            } else if (checks.getContexts() == null || !checks.getContexts().isEmpty()) {
                sett(verdier, "statusChecks", null);
            }
            if (verdier.get("statusChecks").getStatus() == KNOWN) {
                sett(verdier, "statusChecks", sjekkliste(navn));
            }
            sett(verdier, "upToDate", checks.isRequiresBranchUpToDate());
        }
        sett(verdier, "conversations", protection.getRequiredConversationResolution() == null
                ? null : protection.getRequiredConversationResolution().isEnabled());
        sett(verdier, "linearHistory", protection.getRequiredLinearHistory() == null
                ? null : protection.getRequiredLinearHistory().isEnabled());
        sett(verdier, "signatures", signaturkrav);
        sett(verdier, "forcePush", protection.getAllowForcePushes() == null
                ? null : protection.getAllowForcePushes().isEnabled());
        sett(verdier, "deletion", protection.getAllowDeletions() == null
                ? null : protection.getAllowDeletions().isEnabled());
        sett(verdier, "adminBypass", protection.getEnforceAdmins() == null
                ? null : !protection.getEnforceAdmins().isEnabled());
        // Biblioteket eksponerer ikke bypass_pull_request_allowances.
        sett(verdier, "bypass", null);
        if (protection.getRestrictions() != null
                || protection.getLockBranch() != null && protection.getLockBranch().isEnabled()) {
            verdier.put("otherRules", new RepoRuleValue("otherRules", NOT_COMPARABLE)
                    .value("Pushbegrensninger eller låst branch"));
        }
        return new Regelkilde(true, true, verdier);
    }

    public Regelkilde rulesets(final List<GHRepositoryRule> regler) throws IOException {
        if (regler.isEmpty()) {
            return Regelkilde.ingen();
        }
        Map<String, RepoRuleValue> verdier = grunnverdier();
        final TreeSet<String> andreRegler = new TreeSet<>();
        boolean ukjentRegeltype = false;
        for (final GHRepositoryRule regel : regler) {
            final Map<String, RepoRuleValue> delkrav = grunnverdier();
            if (regel.getType() == null || regel.getType() == GHRepositoryRule.Type.UNKNOWN) {
                ukjentRegeltype = true;
                andreRegler.add("Ukjent regeltype");
                continue;
            }
            switch (regel.getType()) {
                case PULL_REQUEST -> {
                    sett(delkrav, "pullRequest", true);
                    sett(delkrav, "approvals", regel.getParameter(REQUIRED_APPROVING_REVIEW_COUNT).orElse(null));
                    sett(delkrav, "dismissStale", regel.getParameter(DISMISS_STALE_REVIEWS_ON_PUSH).orElse(null));
                    sett(delkrav, "lastPush", regel.getParameter(REQUIRE_LAST_PUSH_APPROVAL).orElse(null));
                    sett(delkrav, "codeOwners", regel.getParameter(REQUIRE_CODE_OWNER_REVIEW).orElse(null));
                    sett(delkrav, "conversations", regel.getParameter(REQUIRED_REVIEW_THREAD_RESOLUTION).orElse(null));
                    // Nyere PR-parametre er ikke eksponert av bibliotekets typede API.
                    andreRegler.add("Utvidede PR-krav er ikke kontrollert");
                }
                case REQUIRED_STATUS_CHECKS -> {
                    final List<GHRepositoryRule.StatusCheckConfiguration> checks =
                            regel.getParameter(REQUIRED_STATUS_CHECKS).orElse(null);
                    if (checks == null) {
                        sett(delkrav, "statusChecks", null);
                    } else {
                        final TreeSet<String> navn = new TreeSet<>();
                        for (final GHRepositoryRule.StatusCheckConfiguration check : checks) {
                            navn.add(sjekknavn(check.getContext(), check.getIntegrationId()));
                        }
                        sett(delkrav, "statusChecks", sjekkliste(navn));
                    }
                    sett(delkrav, "upToDate", regel.getParameter(STRICT_REQUIRED_STATUS_CHECKS_POLICY).orElse(null));
                }
                case REQUIRED_LINEAR_HISTORY -> sett(delkrav, "linearHistory", true);
                case REQUIRED_SIGNATURES -> sett(delkrav, "signatures", true);
                case NON_FAST_FORWARD -> sett(delkrav, "forcePush", false);
                case DELETION -> sett(delkrav, "deletion", false);
                default -> andreRegler.add(regel.getType().name());
            }
            verdier = kombiner(verdier, delkrav);
        }
        if (ukjentRegeltype) {
            for (final String nøkkel : new ArrayList<>(verdier.keySet())) {
                verdier.put(nøkkel, new RepoRuleValue(nøkkel, NOT_COMPARABLE));
            }
        }
        if (!andreRegler.isEmpty()) {
            verdier.put("otherRules", new RepoRuleValue("otherRules", NOT_COMPARABLE)
                    .value(String.join(", ", andreRegler)));
        }
        // Branch-regel-API-et returnerer ikke rulesetenes bypass-aktører.
        sett(verdier, "adminBypass", null);
        sett(verdier, "bypass", null);
        return new Regelkilde(true, true, verdier);
    }

    public RepoRulesRow rad(final String repository, final String branch,
                            final Regelkilde classic, final Regelkilde rulesets,
                            final RepoRulesRow.ErrorEnum feil) {
        final Map<String, RepoRuleValue> verdier;
        if (!classic.kjent() || !rulesets.kjent()) {
            verdier = grunnverdier();
            verdier.replaceAll((nøkkel, _) -> new RepoRuleValue(nøkkel, UNKNOWN));
        } else {
            verdier = kombiner(classic.verdier(), rulesets.verdier());
        }
        sett(verdier, "branch", branch);
        sett(verdier, "protection", !classic.kjent() || !rulesets.kjent() ? null
                : classic.finnes() && rulesets.finnes() ? "Classic og ruleset"
                : classic.finnes() ? "Classic" : rulesets.finnes() ? "Ruleset" : "Ingen");
        final List<RepoRuleValue> celler = KOLONNER.stream().map(kolonne -> verdier.get(kolonne.getKey())).toList();
        final boolean uavklart = celler.stream().anyMatch(celle -> celle.getStatus() != KNOWN);
        return new RepoRulesRow(repository, feil != null && !classic.kjent() && !rulesets.kjent()
                ? RepoRulesRow.StatusEnum.FAILED
                : uavklart || feil != null ? RepoRulesRow.StatusEnum.PARTIAL : RepoRulesRow.StatusEnum.READY,
                celler).error(feil);
    }

    public List<RepoRulesColumn> ulikeKolonner(final List<RepoRulesRow> repoer) {
        return KOLONNER.stream().filter(kolonne -> repoer.stream()
                .map(repo -> repo.getValues().stream()
                        .filter(verdi -> verdi.getKey().equals(kolonne.getKey())).findFirst()
                        .orElseGet(() -> new RepoRuleValue(kolonne.getKey(), UNKNOWN)))
                .map(verdi -> verdi.getStatus() == KNOWN ? verdi
                        : new RepoRuleValue(verdi.getKey(), verdi.getStatus()))
                .distinct().limit(2).count() > 1).toList();
    }

    public void validerRad(final RepoRulesRow rad) {
        final Set<String> nøkler = new HashSet<>();
        final Set<String> tillatteNøkler = new HashSet<>(KOLONNER.stream().map(RepoRulesColumn::getKey).toList());
        if (rad.getStatus() == null || rad.getValues() == null) {
            throw new IllegalArgumentException("Mangler regelstatus");
        }
        for (final RepoRuleValue verdi : rad.getValues()) {
            if (verdi == null || !tillatteNøkler.contains(verdi.getKey()) || !nøkler.add(verdi.getKey())
                    || verdi.getStatus() == null
                    || verdi.getStatus() == KNOWN && verdi.getValue() == null
                    || verdi.getValue() != null && verdi.getValue().length() > 65_535) {
                throw new IllegalArgumentException("Ugyldig regelverdi");
            }
        }
        if (!nøkler.equals(tillatteNøkler)) {
            throw new IllegalArgumentException("Ufullstendig regelrad");
        }
    }

    private static Map<String, RepoRuleValue> grunnverdier() {
        final Map<String, RepoRuleValue> verdier = new LinkedHashMap<>();
        for (final RepoRulesColumn kolonne : KOLONNER) {
            sett(verdier, kolonne.getKey(), false);
        }
        sett(verdier, "approvals", 0);
        sett(verdier, "statusChecks", "Ingen");
        sett(verdier, "forcePush", true);
        sett(verdier, "deletion", true);
        sett(verdier, "adminBypass", "Ikke relevant");
        sett(verdier, "bypass", "Ikke relevant");
        sett(verdier, "otherRules", "Ingen");
        return verdier;
    }

    private static Map<String, RepoRuleValue> kombiner(final Map<String, RepoRuleValue> venstre,
                                                       final Map<String, RepoRuleValue> høyre) {
        final Map<String, RepoRuleValue> resultat = new LinkedHashMap<>();
        for (final String nøkkel : venstre.keySet()) {
            final RepoRuleValue første = venstre.get(nøkkel);
            final RepoRuleValue andre = høyre.get(nøkkel);
            if (første.getStatus() != KNOWN || andre.getStatus() != KNOWN) {
                resultat.put(nøkkel, new RepoRuleValue(nøkkel,
                        første.getStatus() == NOT_COMPARABLE || andre.getStatus() == NOT_COMPARABLE
                                ? NOT_COMPARABLE : UNKNOWN)
                        .value(første.getStatus() == NOT_COMPARABLE ? første.getValue()
                                : andre.getStatus() == NOT_COMPARABLE ? andre.getValue() : null));
            } else if (første.equals(andre)) {
                resultat.put(nøkkel, første);
            } else if (nøkkel.equals("approvals")) {
                sett(resultat, nøkkel, Math.max(Integer.parseInt(første.getValue()), Integer.parseInt(andre.getValue())));
            } else if (nøkkel.equals("statusChecks")) {
                final TreeSet<String> sjekker = new TreeSet<>();
                for (final RepoRuleValue verdi : List.of(første, andre)) {
                    if (!verdi.getValue().equals("Ingen")) {
                        sjekker.addAll(List.of(verdi.getValue().split("\n")));
                    }
                }
                sett(resultat, nøkkel, sjekkliste(sjekker));
            } else if (nøkkel.equals("adminBypass") || nøkkel.equals("bypass")) {
                resultat.put(nøkkel, første.getValue().equals("Ikke relevant") ? andre
                        : andre.getValue().equals("Ikke relevant") ? første
                        : new RepoRuleValue(nøkkel, NOT_COMPARABLE));
            } else if (nøkkel.equals("otherRules")) {
                resultat.put(nøkkel, første.getValue().equals("Ingen") ? andre : første);
            } else {
                final boolean tillatelse = nøkkel.equals("forcePush") || nøkkel.equals("deletion");
                sett(resultat, nøkkel, tillatelse
                        ? første.getValue().equals("Ja") && andre.getValue().equals("Ja")
                        : første.getValue().equals("Ja") || andre.getValue().equals("Ja"));
            }
        }
        return resultat;
    }

    private static void sett(final Map<String, RepoRuleValue> verdier, final String nøkkel, final Object verdi) {
        if (verdi instanceof Integer antall && (antall < 0 || antall > 10)) {
            throw new IllegalArgumentException("Ugyldig antall godkjenninger");
        }
        verdier.put(nøkkel, new RepoRuleValue(nøkkel, verdi == null ? UNKNOWN : KNOWN)
                .value(verdi == null ? null : verdi instanceof Boolean flagg ? flagg ? "Ja" : "Nei" : verdi.toString()));
    }

    private static String sjekknavn(final String context, final Integer appId) {
        if (context == null || context.isBlank() || context.length() > 1000
                || context.codePoints().anyMatch(Character::isISOControl) || appId != null && appId < -1) {
            throw new IllegalArgumentException("Ugyldig sjekk");
        }
        return context + " [app: " + (appId == null || appId == -1 ? "alle" : appId) + "]";
    }

    private static String sjekkliste(final TreeSet<String> navn) {
        final String resultat = navn.isEmpty() ? "Ingen" : String.join("\n", navn);
        if (resultat.length() > 65_535) {
            throw new IllegalArgumentException("For stor sjekkliste");
        }
        return resultat;
    }
}
