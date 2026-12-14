package no.nav.teamarbeidsforhold.githubapp.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Embeddable
public class RepoRegelverdi {
    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "rule_value", length = Integer.MAX_VALUE)
    private String value;
}
