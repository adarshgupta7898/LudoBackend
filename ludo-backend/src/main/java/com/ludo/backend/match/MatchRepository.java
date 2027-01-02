package com.ludo.backend.match;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MatchRepository extends JpaRepository<Match, String> {
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select m from Match m where m.id = :id")
	Optional<Match> lockById(@Param("id") String id);

	List<Match> findTop100ByTurnDeadlineAtLessThanEqualAndPhaseInOrderByTurnDeadlineAt(
			Instant deadline, Collection<String> phases);
}
