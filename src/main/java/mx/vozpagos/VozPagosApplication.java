package mx.vozpagos;

import java.util.Arrays;
import mx.vozpagos.storage.Db;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@SpringBootApplication
public class VozPagosApplication {

    /** Con este argumento solo se aplican las migraciones de la base y el proceso termina (lo usa el despliegue). */
    static final String MIGRATE_ONLY = "--solo-migrar";

    public static void main(String[] args) {
        if (Arrays.asList(args).contains(MIGRATE_ONLY)) {
            var context = new SpringApplicationBuilder(MigrateOnly.class).web(WebApplicationType.NONE)
                    .bannerMode(org.springframework.boot.Banner.Mode.OFF).run(args);
            System.exit(SpringApplication.exit(context));
        }
        SpringApplication.run(VozPagosApplication.class, args);
    }

    /** Lee la misma configuración que la app (config/application.properties) pero no arranca nada más. */
    @Configuration(proxyBeanMethods = false)
    static class MigrateOnly {

        @Bean
        ApplicationRunner migrate(@Value("${vozpagos.db.url:}") String url,
                                  @Value("${vozpagos.db.user:sayso_app}") String user,
                                  @Value("${vozpagos.db.password:}") String password,
                                  @Value("${vozpagos.db.migrate-user:}") String migrateUser,
                                  @Value("${vozpagos.db.migrate-password:}") String migratePassword) {
            return args -> {
                if (url.isBlank()) {
                    System.out.println("Sin vozpagos.db.url: no hay base de datos que migrar.");
                    return;
                }
                Db.migrate(url, user, password, migrateUser, migratePassword);
                System.out.println("Migraciones aplicadas.");
            };
        }
    }
}
