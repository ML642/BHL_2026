package app.rubblemesh.hq;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/** HQ server: victim registry fed by rescuer phones, live dashboard over SSE (SPEC §13, §14). */
@SpringBootApplication
@EnableScheduling
public class HqApplication {

    public static void main(String[] args) {
        SpringApplication.run(HqApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
