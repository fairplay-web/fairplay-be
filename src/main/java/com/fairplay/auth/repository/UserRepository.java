package com.fairplay.auth.repository;

import com.fairplay.auth.entity.User;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, UUID> {
    Optional<User> findByGoogleSubject(String googleSubject);

    // A single PostgreSQL statement also handles simultaneous first logins safely.
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            INSERT INTO users (id, google_subject, email, name, created_at, updated_at, last_login_at)
            VALUES (:id, :subject, :email, :name, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            ON CONFLICT (google_subject) DO UPDATE
            SET email = EXCLUDED.email, name = EXCLUDED.name,
                updated_at = CURRENT_TIMESTAMP, last_login_at = CURRENT_TIMESTAMP
            """, nativeQuery = true)
    void upsertGoogleUser(@Param("id") UUID id, @Param("subject") String subject,
                          @Param("email") String email, @Param("name") String name);
}
