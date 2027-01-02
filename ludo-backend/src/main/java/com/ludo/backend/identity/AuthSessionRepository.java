package com.ludo.backend.identity;

import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuthSessionRepository extends JpaRepository<AuthSession, String> {
	Optional<AuthSession> findByRotatedFromTokenHash(byte[] rotatedFromTokenHash);
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select s from AuthSession s where s.refreshTokenHash = :refreshTokenHash")
	Optional<AuthSession> lockByRefreshTokenHash(@Param("refreshTokenHash") byte[] refreshTokenHash);
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select s from AuthSession s where s.id = :id")
	Optional<AuthSession> lockById(@Param("id") String id);
}
