package com.sentinelpay.common.enums;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RoleTest {

    @Test
    @DisplayName("Should contain required roles with ROLE_ prefix")
    void shouldContainRequiredRoles() {
        assertThat(Role.values()).containsExactlyInAnyOrder(Role.ROLE_USER, Role.ROLE_ADMIN);
    }

    @Test
    @DisplayName("Should parse valid role names")
    void shouldParseValidRoleNames() {
        assertThat(Role.valueOf("ROLE_USER")).isEqualTo(Role.ROLE_USER);
        assertThat(Role.valueOf("ROLE_ADMIN")).isEqualTo(Role.ROLE_ADMIN);
    }
}
