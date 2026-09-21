package com.sentinelpay.auth.repository;

import com.sentinelpay.auth.entity.UserEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for {@link UserEntity}.
 * <p>
 * Because {@code roles} is {@code EAGER} on {@code UserEntity},
 * all find methods automatically join and fetch the user's roles
 * in a single query — no additional fetch needed.
 * </p>
 */
@Repository
public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByUsername(String username);

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);
}
