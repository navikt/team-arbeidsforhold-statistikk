package no.nav.teamarbeidsforhold.githubapp.config;

import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import static org.springframework.security.config.Customizer.withDefaults;

@Configuration
@EnableWebSecurity
@Profile("!local")
public class SikkerhetsKonfigurasjon {
    @Bean
    public SecurityFilterChain securityFilterChain(final HttpSecurity http) {
        final PathPatternRequestMatcher.Builder stier = PathPatternRequestMatcher.withDefaults();
        final RequestMatcher helseprober = new AndRequestMatcher(EndpointRequest.to("health"),
                new OrRequestMatcher(stier.matcher(HttpMethod.GET, "/actuator/health/liveness"),
                        stier.matcher(HttpMethod.GET, "/actuator/health/readiness")));

        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers(helseprober).permitAll()
                        .anyRequest().authenticated()
                )
                .oauth2ResourceServer(oauth2 ->
                        oauth2.jwt(withDefaults())
                )
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable);
        return http.build();
    }
}


