package com.ludo.backend.identity;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountRepository extends JpaRepository<Account, String> {
	Optional<Account> findByIdAndDeletedAtIsNull(String id);
}
