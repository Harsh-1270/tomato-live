package com.tomato.live.auth;

import com.tomato.live.common.AppProperties;
import com.tomato.live.common.IdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;

/**
 * Optionally bootstraps a single ADMIN account when app.admin.email and app.admin.password
 * are configured via environment variables or local ignored properties (since public self-signup
 * blocks Role.ADMIN).
 */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private final AppProperties properties;
    private final ActorRepository actorRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public AdminBootstrapRunner(
            AppProperties properties,
            ActorRepository actorRepository,
            PasswordEncoder passwordEncoder,
            Clock clock
    ) {
        this.properties = properties;
        this.actorRepository = actorRepository;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        AppProperties.Admin admin = properties.admin();
        if (admin == null || admin.email() == null || admin.email().isBlank()
                || admin.password() == null || admin.password().isBlank()) {
            return;
        }
        String email = admin.email().trim().toLowerCase(Locale.ROOT);
        if (actorRepository.existsByEmailIgnoreCase(email)) {
            return;
        }
        String name = (admin.name() == null || admin.name().isBlank()) ? "Tomato Ops Admin" : admin.name().trim();
        actorRepository.save(new Actor(
                IdGenerator.next(Role.ADMIN.getIdPrefix()),
                Role.ADMIN,
                email,
                passwordEncoder.encode(admin.password()),
                name,
                null,
                null,
                Instant.now(clock)
        ));
        log.info("Bootstrapped OPS ADMIN account for {}", email);
    }
}
