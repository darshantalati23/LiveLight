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
 */
@ConfigurationProperties("livelight")
public record Settings(boolean secureCookies, List<String> allowedOrigins, boolean behindProxy, String registration,
                       boolean guestRooms, String adminSetupCode, String version) {

    public Settings {
        allowedOrigins = allowedOrigins == null ? List.of() : allowedOrigins;
    }
}
