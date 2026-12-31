package no.nav.teamarbeidsforhold.githubapp.repository;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import no.nav.teamarbeidsforhold.githubapp.entity.CveNvd;

@RequiredArgsConstructor
public final class CveNvdLagringImpl implements CveNvdLagring {
    private final EntityManager entityManager;

    @Override
    public void lagreFraImport(final CveNvd nvdRad) {
        // Hibernate 7.4.18.Final feiler i merge for ny CveNvd med @MapsId.
        // Fjern fragmentet når vanlig save() består regresjonstestene i VulnerabilityServiceTest.
        if (entityManager.find(CveNvd.class, nvdRad.getCveId()) == null) {
            entityManager.persist(nvdRad);
        } else {
            entityManager.merge(nvdRad);
        }
    }
}
