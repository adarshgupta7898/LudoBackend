package com.ludo.backend.rooms;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoomRepository extends JpaRepository<Room, String> {
	Optional<Room> findByCodeAndStatus(String code, String status);
	boolean existsByCodeAndStatusNot(String code, String status);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select r from Room r where r.id = :id")
	Optional<Room> lockById(@Param("id") String id);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select r from Room r where r.code = :code and r.status = :status")
	Optional<Room> lockByCodeAndStatus(@Param("code") String code, @Param("status") String status);
}
