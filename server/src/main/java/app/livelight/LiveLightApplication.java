package app.livelight;

import java.time.Clock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class LiveLightApplication {

    public static void main(String[] args) {
        SpringApplication.run(LiveLightApplication.class, args);
    }

    /** Injected so tests can move time. Several instances would need the database's clock instead. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
