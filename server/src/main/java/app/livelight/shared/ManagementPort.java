package app.livelight.shared;

import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

/**
 * The port of the private management listener, once it is open. SecurityConfig lets the
 * Prometheus scrape through only on this port, so a request that reaches the public
 * application port (through nginx or directly) is refused even if someone later maps
 * the endpoint there by mistake.
 *
 * -1 until the listener starts, and for ever if management shares the application port:
 * then nothing is allowed to scrape at all, which is the safe failure.
 */
@Component
public class ManagementPort implements ApplicationListener<WebServerInitializedEvent> {

    private volatile int port = -1;

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        // Spring Boot names the child context that runs the management server "management".
        if ("management".equals(event.getApplicationContext().getServerNamespace())) port = event.getWebServer().getPort();
    }

    public boolean is(int localPort) {
        return port > 0 && localPort == port;
    }
}
