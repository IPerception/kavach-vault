package com.kavach.repository;

import com.kavach.domain.VaultUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface VaultUserRepository extends JpaRepository<VaultUser, Long> {

    Optional<VaultUser> findByUsername(String username);

    boolean existsByUsername(String username);

    /** The vault's single user (Kavach is single-user), if the vault is set up. */
    Optional<VaultUser> findFirstByOrderByIdAsc();
}
