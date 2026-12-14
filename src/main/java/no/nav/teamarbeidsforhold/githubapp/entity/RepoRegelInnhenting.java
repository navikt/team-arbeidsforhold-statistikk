package no.nav.teamarbeidsforhold.githubapp.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@Entity
@Table(name = "repo_rule_fetch")
public class RepoRegelInnhenting {
    @Id
    @Column(name = "id", nullable = false, length = 50)
    private String id;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "error", length = 20)
    private String error;

    @Column(name = "last_attempt")
    private Instant lastAttempt;

    @Column(name = "last_success")
    private Instant lastSuccess;
}
