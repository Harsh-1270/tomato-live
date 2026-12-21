package com.tomato.live.auth;

import com.tomato.live.common.IdGenerator;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.error.ErrorCode;
import com.tomato.live.common.security.JwtService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;

@Service
public class AuthService {

    private final ActorRepository actorRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final Clock clock;

    public AuthService(
            ActorRepository actorRepository,
            RiderRepository riderRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            Clock clock
    ) {
        this.actorRepository = actorRepository;
        this.riderRepository = riderRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.clock = clock;
    }

    @Transactional
    public AuthDtos.AuthResponse register(AuthDtos.RegisterRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        if (actorRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ApiException(ErrorCode.CONFLICT, "An account with this email already exists");
        }
        // Prevent self-registration as ADMIN via public endpoint
        if (request.role() == Role.ADMIN) {
            throw new ApiException(ErrorCode.FORBIDDEN, "ADMIN accounts cannot be self-registered");
        }
        Instant now = Instant.now(clock);
        String id = IdGenerator.next(request.role().getIdPrefix());
        String hash = passwordEncoder.encode(request.password());
        Actor actor = new Actor(id, request.role(), normalizedEmail, hash, request.name().trim(), request.lat(), request.lng(), now);
        actorRepository.save(actor);

        Integer capacity = null;
        if (request.role() == Role.RIDER) {
            capacity = request.riderCapacity() != null ? request.riderCapacity() : 2;
            riderRepository.save(new Rider(id, capacity, now));
        }

        String token = jwtService.issueToken(id, actor.getRole());
        return new AuthDtos.AuthResponse(id, actor.getEmail(), actor.getName(), actor.getRole(), token, capacity);
    }

    @Transactional(readOnly = true)
    public AuthDtos.AuthResponse login(AuthDtos.LoginRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        Actor actor = actorRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> new ApiException(ErrorCode.INVALID_CREDENTIALS, "Invalid email or password"));
        if (!passwordEncoder.matches(request.password(), actor.getPasswordHash())) {
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS, "Invalid email or password");
        }
        Integer capacity = actor.getRole() == Role.RIDER
                ? riderRepository.findById(actor.getId()).map(Rider::getMaxCapacity).orElse(null)
                : null;
        String token = jwtService.issueToken(actor.getId(), actor.getRole());
        return new AuthDtos.AuthResponse(actor.getId(), actor.getEmail(), actor.getName(), actor.getRole(), token, capacity);
    }

    @Transactional(readOnly = true)
    public AuthDtos.MeResponse me(String actorId) {
        Actor actor = actorRepository.findById(actorId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Actor not found"));
        if (actor.getRole() == Role.RIDER) {
            Rider rider = riderRepository.findById(actorId).orElse(null);
            return new AuthDtos.MeResponse(
                    actor.getId(), actor.getEmail(), actor.getName(), actor.getRole(),
                    rider != null && rider.getLastLat() != null ? rider.getLastLat() : actor.getLat(),
                    rider != null && rider.getLastLng() != null ? rider.getLastLng() : actor.getLng(),
                    rider != null ? rider.getMaxCapacity() : null,
                    rider != null ? rider.getActiveOrders() : null,
                    rider != null ? rider.isOnline() : null
            );
        }
        return new AuthDtos.MeResponse(
                actor.getId(), actor.getEmail(), actor.getName(), actor.getRole(),
                actor.getLat(), actor.getLng(), null, null, null
        );
    }
}
