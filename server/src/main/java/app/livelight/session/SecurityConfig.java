package app.livelight.session;

import java.io.IOException;
import java.net.URI;
import java.util.Set;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import app.livelight.shared.ManagementPort;
import app.livelight.shared.Settings;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Spring Security supplies response headers, bcrypt and a closed default. Who may
 * do what depends on the room in the path, so SessionService decides that.
 */
@Configuration
class SecurityConfig {

    @Bean
    SecurityFilterChain security(HttpSecurity http, Settings settings, ManagementPort management) throws Exception {
        // The scrape is allowed only on the private management listener, never on the application port.
        // Only health and prometheus are exposed at all (application.yml), so this cannot open anything else.
        RequestMatcher scrape = request -> management.is(request.getLocalPort()) && request.getRequestURI().startsWith("/actuator/");
        return http
                // OriginFilter and SameSite=Strict cookies take the place of CSRF tokens.
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .headers(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(r -> r.requestMatchers("/api/v1/**", "/actuator/health", "/error").permitAll()
                        .requestMatchers(scrape).permitAll().anyRequest().denyAll())
                .addFilterAfter(new OriginFilter(settings), HeaderWriterFilter.class)
                .build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /** Accounts are in AccountService. Defining this stops Spring Boot from inventing a user of its own. */
    @Bean
    UserDetailsService noUsers() {
        return new InMemoryUserDetailsManager();
    }

    /**
     * Another website must not be able to use a visitor's cookies here. Applies to
     * every request that can change something, and to WebSocket handshakes, which
     * browsers do not protect with CORS.
     */
    static class OriginFilter extends OncePerRequestFilter {

        private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS");
        private static final int MAX_BODY = 64 * 1024;
        private final Settings settings;

        OriginFilter(Settings settings) {
            this.settings = settings;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            // Tomcat does not limit JSON bodies. Browsers always say how long theirs is.
            if (request.getContentLengthLong() > MAX_BODY || request.getHeader("Transfer-Encoding") != null) {
                refuse(response, 413, "INVALID");
                return;
            }
            boolean safe = SAFE.contains(request.getMethod()) && request.getHeader("Upgrade") == null;
            if (safe || allowed(request.getHeader("Origin"), request.getHeader("Host"))) {
                chain.doFilter(request, response);
                return;
            }
            refuse(response, 403, "BAD_ORIGIN");
        }

        private static void refuse(HttpServletResponse response, int status, String code) throws IOException {
            response.setStatus(status);
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":\"" + code + "\",\"detail\":null}");
        }

        private boolean allowed(String origin, String host) {
            if (origin == null) return false;
            if (settings.allowedOrigins().contains(origin)) return true;
            try {
                // Scheme is ignored: behind a TLS proxy this server only sees plain HTTP.
                String authority = URI.create(origin).getAuthority();
                return authority != null && authority.equalsIgnoreCase(host);
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
    }
}
