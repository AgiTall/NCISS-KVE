package kz.nciskve;

import kz.nciskve.service.SeedService;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.security.Security;

@SpringBootApplication
public class NcisKveApplication {

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    public static void main(String[] args) {
        System.out.println("================================================================");
        System.out.println("  НЦИС-КВЭ — Информационная система комплексной экспертизы (Java)");
        System.out.println("  Откройте в браузере: http://127.0.0.1:8000");
        System.out.println("================================================================");
        SpringApplication.run(NcisKveApplication.class, args);
    }

    @Bean
    ApplicationRunner seedRunner(SeedService seedService) {
        return args -> seedService.seedIfEmpty();
    }
}
