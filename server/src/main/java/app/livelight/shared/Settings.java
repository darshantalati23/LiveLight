package app.livelight.shared;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** The `livelight.*` settings in application.yml. */
@ConfigurationProperties("livelight")
public record Settings(boolean secureCookies, List<String> allowedOrigins, boolean behindProxy) {

    public Settings {
        allowedOrigins = allowedOrigins == null ? List.of() : allowedOrigins;
    }
}
