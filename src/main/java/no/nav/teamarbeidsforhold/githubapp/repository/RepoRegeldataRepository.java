package no.nav.teamarbeidsforhold.githubapp.repository;

import no.nav.teamarbeidsforhold.githubapp.entity.RepoRegeldata;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface RepoRegeldataRepository extends JpaRepository<RepoRegeldata, Long> {
    @EntityGraph(attributePaths = {"values", "repo"})
    @Query("select data from RepoRegeldata data order by data.repo.fullName")
    List<RepoRegeldata> finnAlleMedVerdier();
}
