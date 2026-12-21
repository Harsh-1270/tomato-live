package com.tomato.live.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface ActorRepository extends JpaRepository<Actor, String> {
    Optional<Actor> findByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCase(String email);
}
