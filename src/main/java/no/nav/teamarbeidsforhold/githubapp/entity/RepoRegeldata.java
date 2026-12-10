package no.nav.teamarbeidsforhold.githubapp.entity;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.util.LinkedHashMap;
import java.util.Map;

@Getter
@Setter
@Entity
@Table(name = "repo_rule_data")
public class RepoRegeldata {
    @Id
    @Column(name = "repo_id", nullable = false)
    private Long repoId;

    @MapsId
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "repo_id", nullable = false)
    private Repo repo;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "error", length = 20)
    private String error;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "repo_rule_value", joinColumns = @JoinColumn(name = "repo_id"))
    @MapKeyColumn(name = "rule_key", length = 50)
    private Map<String, RepoRegelverdi> values = new LinkedHashMap<>();
}
