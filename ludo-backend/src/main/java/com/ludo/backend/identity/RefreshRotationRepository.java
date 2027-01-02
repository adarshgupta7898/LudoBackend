package com.ludo.backend.identity;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RefreshRotationRepository extends JpaRepository<RefreshRotation, RefreshRotationId> {
	Optional<RefreshRotation> findBySessionIdAndOldTokenHash(String sessionId, byte[] oldTokenHash);
	Optional<RefreshRotation> findByOldTokenHash(byte[] oldTokenHash);
	Optional<RefreshRotation> findByReplacementTokenHash(byte[] replacementTokenHash);
	Optional<RefreshRotation> findBySessionIdAndRequestId(String sessionId, String requestId);
}
