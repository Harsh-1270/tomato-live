package com.tomato.live.common.security;

import com.tomato.live.auth.Role;

public record JwtPrincipal(String actorId, Role role) {}
