package net.rdlultra;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.modulith.Modulithic;

@Modulithic(sharedModules = "shared")
@SpringBootApplication
public class UltraApplication {

    public static void main(String[] args) {
        SpringApplication.run(UltraApplication.class, args);
    }
}
