package com.fairplay.space.repository;

import com.fairplay.space.entity.Space;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.time.OffsetDateTime;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpaceRepository extends JpaRepository<Space, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select space from Space space where space.id = :id")
    Optional<Space> findByIdForUpdate(@Param("id") Long id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE spaces SET team_building_opens_at = :opensAt, team_building_closes_at = :closesAt,
                              updated_at = :now, version = version + 1
            WHERE id = :id AND version = :expectedVersion
            """, nativeQuery = true)
    int updateTeamBuildingPeriod(@Param("id") Long id, @Param("opensAt") OffsetDateTime opensAt,
                                 @Param("closesAt") OffsetDateTime closesAt, @Param("now") OffsetDateTime now,
                                 @Param("expectedVersion") Long expectedVersion);
}
