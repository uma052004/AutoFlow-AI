package ai.autoflow;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AutoFlowApplication {
    public static void main(String[] args) {
        SpringApplication.run(AutoFlowApplication.class, args);
    }
}
