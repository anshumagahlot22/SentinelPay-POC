package com.sentinelpay.auth.repository;

import com.sentinelpay.auth.entity.RoleEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for {@link RoleEntity}.
 * <p>
 * Used during user registration to look up the {@code RoleEntity} for a given
 * role name (e.g., "ROLE_USER") and assign it to the new user via the join table.
 * </p>
 */
@Repository
public interface RoleRepository extends JpaRepository<RoleEntity, UUID> {

    Optional<RoleEntity> findByName(String name);
}
