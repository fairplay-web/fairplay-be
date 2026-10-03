package com.fairplay.space.repository;

import com.fairplay.space.entity.SpaceJoinCode;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpaceJoinCodeRepository extends JpaRepository<SpaceJoinCode, Long> {
    Optional<SpaceJoinCode> findByCode(String code);
    Optional<SpaceJoinCode> findBySpaceId(Long spaceId);
    boolean existsBySpaceId(Long spaceId);

    @Query("select c.spaceId from SpaceJoinCode c where c.code = :code")
    Optional<Long> findSpaceIdByCode(@Param("code") String code);

    @Modifying
    @Query("delete from SpaceJoinCode c where c.spaceId = :spaceId")
    void deleteBySpaceId(@Param("spaceId") Long spaceId);

    // ON CONFLICT keeps the transaction usable when another space generates the same code.
    @Modifying
    @Query(value = """
            INSERT INTO space_join_codes (space_id, code, created_at, expires_at)
            VALUES (:spaceId, :code, :createdAt, :expiresAt)
            ON CONFLICT (code) DO NOTHING
            """, nativeQuery = true)
    int insertIfCodeAvailable(@Param("spaceId") Long spaceId, @Param("code") String code,
                              @Param("createdAt") OffsetDateTime createdAt,
                              @Param("expiresAt") OffsetDateTime expiresAt);
}
