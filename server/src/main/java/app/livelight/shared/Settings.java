package app.livelight.shared;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The `livelight.*` settings in application.yml. Everything an administrator can
 * change while the server runs is in `admin.PlatformSettings` instead.
 *
 * @param registration   who may register until an administrator decides: open, invite or closed
 * @param guestRooms     whether rooms can be created without an account until an administrator decides
 * @param adminSetupCode lets its holder create the first administrator. Useless once one exists
 * @param instance       this replica's name, for logs and the console
 * @param replicas       how many replicas are expected, for limits while Redis is unreachable
 * @param diagnostics    adds the replica's name to live messages. For tests, not for production
 */
@ConfigurationProperties("livelight")
public record Settings(boolean secureCookies, List<String> allowedOrigins, boolean behindProxy, String registration,
                       boolean guestRooms, String adminSetupCode, String version, String instance, int replicas, boolean diagnostics) {

    public Settings {
        allowedOrigins = allowedOrigins == null ? List.of() : allowedOrigins;
        instance = instance == null || instance.isBlank() ? "local" : instance.strip();
        replicas = Math.max(1, replicas);
    }
}
