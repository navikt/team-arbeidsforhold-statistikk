package no.nav.teamarbeidsforhold.githubapp.repository;

import no.nav.teamarbeidsforhold.githubapp.entity.Repo;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface RepoRepository extends JpaRepository<Repo, Long> {
    @Query("""
            select repo from Repo repo where repo.lastSeen = (
                select innhenting.lastSuccess from RepoRegelInnhenting innhenting where innhenting.id = :innhentingId
            )
            """)
    List<Repo> finnSistSynkroniserteRepoer(@Param("innhentingId") String innhentingId);
}
