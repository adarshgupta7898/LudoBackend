package com.ludo.backend.match;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MatchCommandRepository extends JpaRepository<MatchCommand, MatchCommandId> {
	Optional<MatchCommand> findByMatchIdAndCommandId(String matchId, String commandId);
}
