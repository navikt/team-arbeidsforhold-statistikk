package no.nav.teamarbeidsforhold.githubapp.components;

import lombok.extern.slf4j.Slf4j;
import no.nav.teamarbeidsforhold.githubapp.entity.Repo;
import no.nav.teamarbeidsforhold.githubapp.repository.RepoRepository;
import org.kohsuke.github.GHRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Component
public final class RepoSynkronisering {
    private final RepoRepository repository;

    public RepoSynkronisering(final RepoRepository repository) {
        this.repository = repository;
    }

    public record Repodata(long id, String fullName, String cloneUrl, String defaultBranch, boolean archived) {
        public Repodata {
            if (id <= 0) {
                throw new IllegalArgumentException("Ugyldig GitHub-repo-id");
            }
            if (fullName == null || fullName.length() > 250
                    || !fullName.matches("navikt/(?!\\.{1,2}$)[A-Za-z0-9_.-]+")) {
                throw new IllegalArgumentException("Ugyldig teamrepo");
            }
            if (cloneUrl == null || cloneUrl.length() > 250
                    || !("https://github.com/" + fullName + ".git").equals(cloneUrl)) {
                throw new IllegalArgumentException("Ugyldig clone-URL");
            }
            if (defaultBranch != null && (defaultBranch.isBlank() || defaultBranch.length() > 250
                    || defaultBranch.codePoints().anyMatch(Character::isISOControl))) {
                throw new IllegalArgumentException("Ugyldig default branch");
            }
        }

        public static Repodata fraGithub(final GHRepository repo) {
            return new Repodata(repo.getId(), repo.getFullName(), repo.getHttpTransportUrl(),
                    repo.getDefaultBranch(), repo.isArchived());
        }
    }

    public Map<String, Repo> synkroniser(final List<Repodata> repoer, final Instant tidspunkt) {
        final Map<String, Long> idPerNavn = new HashMap<>();
        final Set<Long> ider = new HashSet<>();
        for (final Repodata repo : repoer) {
            if (!ider.add(repo.id()) || idPerNavn.putIfAbsent(repo.fullName(), repo.id()) != null) {
                throw new IllegalArgumentException("Duplisert teamrepo");
            }
        }
        final Map<Long, Repo> lagrede = new HashMap<>();
        for (final Repo repo : repository.findAll()) {
            lagrede.put(repo.getId(), repo);
            if (!ider.contains(repo.getId())) {
                log.warn("Repo-id {} mangler i teamlisten; eksisterende data beholdes", repo.getId());
            }
            final Long nyEier = idPerNavn.get(repo.getFullName());
            if (nyEier != null && !nyEier.equals(repo.getId())) {
                repo.setFullName(null);
            }
        }
        // Frigi gjenbrukte navn før nye navn tildeles, også når to repoer bytter navn.
        repository.flush();
        final Map<String, Repo> synkroniserte = new HashMap<>();
        for (final Repodata data : repoer) {
            final Repo repo = lagrede.computeIfAbsent(data.id(), repoId -> {
                final Repo nytt = new Repo();
                nytt.setId(repoId);
                return nytt;
            });
            repo.setFullName(data.fullName());
            repo.setCloneUrl(data.cloneUrl());
            repo.setDefaultBranch(data.defaultBranch());
            repo.setArchived(data.archived());
            repo.setLastSeen(tidspunkt);
            synkroniserte.put(data.fullName(), repo);
        }
        for (final Repo repo : repository.saveAll(synkroniserte.values())) {
            synkroniserte.put(repo.getFullName(), repo);
        }
        return synkroniserte;
    }
}
