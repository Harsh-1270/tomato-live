package com.tomato.live.eval;

import com.tomato.live.auth.*;
import com.tomato.live.common.GeoUtils;
import com.tomato.live.common.IdGenerator;
import com.tomato.live.common.security.JwtService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Automated evaluation & sandbox seeding hook.
 * Disabled completely (returns 404) unless app.eval.enabled=true (EVAL_ENDPOINTS_ENABLED=true).
 */
@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(prefix = "app.eval", name = "enabled", havingValue = "true")
@Tag(name = "Eval", description = "Flag-gated test hook for provisioning evaluation actors")
public class EvalController {

    private static final String EVAL_PASSWORD_PLACEHOLDER = "{eval-token-only}";

    private final ActorRepository actorRepository;
    private final RiderRepository riderRepository;
    private final JwtService jwtService;
    private final Clock clock;

    public EvalController(
            ActorRepository actorRepository,
            RiderRepository riderRepository,
            JwtService jwtService,
            Clock clock
    ) {
        this.actorRepository = actorRepository;
        this.riderRepository = riderRepository;
        this.jwtService = jwtService;
        this.clock = clock;
    }

    @PostMapping("/actors")
    @Transactional
    @Operation(summary = "Bulk-create riders, restaurants, and customers near a coordinate with JWT tokens")
    public ResponseEntity<EvalDtos.EvalActorsResponse> createActors(@Valid @RequestBody EvalDtos.EvalActorsRequest req) {
        Instant now = Instant.now(clock);
        int capacity = req.riderCapacity() != null ? req.riderCapacity() : 2;
        double baseLat = req.near().lat();
        double baseLng = req.near().lng();

        List<Actor> actorsToSave = new ArrayList<>(req.riders() + req.restaurants() + req.customers());
        List<Rider> ridersToSave = new ArrayList<>(req.riders());
        List<EvalDtos.EvalRider> riderDtos = new ArrayList<>(req.riders());
        List<EvalDtos.EvalActor> restaurantDtos = new ArrayList<>(req.restaurants());
        List<EvalDtos.EvalActor> customerDtos = new ArrayList<>(req.customers());

        for (int i = 0; i < req.riders(); i++) {
            String id = IdGenerator.next(Role.RIDER.getIdPrefix());
            actorsToSave.add(new Actor(
                    id, Role.RIDER, id + "@eval.tomato.local", EVAL_PASSWORD_PLACEHOLDER,
                    "Eval Rider " + (i + 1), null, null, now
            ));
            // Riders start OFFLINE until their first POST /api/riders/:id/location ping
            ridersToSave.add(new Rider(id, capacity, now));
            riderDtos.add(new EvalDtos.EvalRider(id, jwtService.issueToken(id, Role.RIDER), capacity));
        }

        for (int i = 0; i < req.restaurants(); i++) {
            String id = IdGenerator.next(Role.RESTAURANT.getIdPrefix());
            double[] coords = req.restaurants() == 1
                    ? new double[]{baseLat, baseLng}
                    : GeoUtils.offsetMeters(baseLat, baseLng, 80 + (i % 5) * 75, (i * 137.5) % 360.0);
            actorsToSave.add(new Actor(
                    id, Role.RESTAURANT, id + "@eval.tomato.local", EVAL_PASSWORD_PLACEHOLDER,
                    "Eval Kitchen " + (i + 1), coords[0], coords[1], now
            ));
            restaurantDtos.add(new EvalDtos.EvalActor(id, jwtService.issueToken(id, Role.RESTAURANT)));
        }

        for (int i = 0; i < req.customers(); i++) {
            String id = IdGenerator.next(Role.CUSTOMER.getIdPrefix());
            double[] coords = GeoUtils.offsetMeters(baseLat, baseLng, 300 + (i % 8) * 120, (i * 97.3) % 360.0);
            actorsToSave.add(new Actor(
                    id, Role.CUSTOMER, id + "@eval.tomato.local", EVAL_PASSWORD_PLACEHOLDER,
                    "Eval Customer " + (i + 1), coords[0], coords[1], now
            ));
            customerDtos.add(new EvalDtos.EvalActor(id, jwtService.issueToken(id, Role.CUSTOMER)));
        }

        actorRepository.saveAll(actorsToSave);
        if (!ridersToSave.isEmpty()) {
            riderRepository.saveAll(ridersToSave);
        }

        return ResponseEntity.ok(new EvalDtos.EvalActorsResponse(riderDtos, restaurantDtos, customerDtos));
    }
}
