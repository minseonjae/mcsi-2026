package info.mcserver;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class McsiApplication {

    public static void main(String[] args) {
        SpringApplication.run(McsiApplication.class, args);
    }
}
