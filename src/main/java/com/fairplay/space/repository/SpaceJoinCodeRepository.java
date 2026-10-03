package com.fairplay.space.repository;

import com.fairplay.space.entity.SpaceJoinCode;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpaceJoinCodeRepository extends JpaRepository<SpaceJoinCode, Long> {

    Optional<SpaceJoinCode> findByCode(String code);

    Optional<SpaceJoinCode> findFirstBySpaceIdAndExpiresAtAfterOrderByCreatedAtDesc(
            Long spaceId,
            OffsetDateTime expiresAt
    );

    boolean existsBySpaceId(Long spaceId);

    void deleteBySpaceId(Long spaceId);
}
