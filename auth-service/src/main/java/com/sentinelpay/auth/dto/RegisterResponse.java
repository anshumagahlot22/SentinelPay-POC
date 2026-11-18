package com.sentinelpay.auth.dto;

import java.util.Set;
import java.util.UUID;

/**
 * Response returned after successful user registration.
 *
 * @param id the newly created user's UUID
 * @param username the user's username
 * @param email the user's email address
 * @param roles the assigned role names
 */
public record RegisterResponse(
        UUID id,
        String username,
        String email,
        Set<String> roles
) {}
