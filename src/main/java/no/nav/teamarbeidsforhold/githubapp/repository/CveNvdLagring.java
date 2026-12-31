package no.nav.teamarbeidsforhold.githubapp.repository;

import no.nav.teamarbeidsforhold.githubapp.entity.CveNvd;

public interface CveNvdLagring {
    void lagreFraImport(final CveNvd nvdRad);
}
