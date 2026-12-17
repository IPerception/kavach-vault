package com.kavach.repository;

import com.kavach.domain.Credential;
import com.kavach.domain.VaultUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CredentialRepository extends JpaRepository<Credential, Long> {

    List<Credential> findAllByUser(VaultUser user);
}
