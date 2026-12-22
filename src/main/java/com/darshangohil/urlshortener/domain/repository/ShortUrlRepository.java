package com.darshangohil.urlshortener.domain.repository;

import com.darshangohil.urlshortener.domain.entities.ShortUrl;
import com.darshangohil.urlshortener.domain.models.UserUrlStats;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ShortUrlRepository extends JpaRepository<ShortUrl, Long>,
        JpaSpecificationExecutor<ShortUrl> {

    // @EntityGraph rather than "join fetch": a fetch join with a Pageable forces
    // Hibernate to paginate in memory (HHH000104), which defeats the point.
    /** Public, enabled links that have not expired as of {@code now}: the home page listing. */
    @EntityGraph(attributePaths = "createdBy")
    @Query("""
            SELECT su FROM ShortUrl su
            WHERE su.isPrivate = false
              AND su.disabled = false
              AND (su.expiresAt IS NULL OR su.expiresAt > :now)
            """)
    Page<ShortUrl> findActivePublicShortUrls(Instant now, Pageable pageable);

    /** Redeclared only to add the entity graph; see ShortUrlSpecifications. */
    @Override
    @EntityGraph(attributePaths = "createdBy")
    Page<ShortUrl> findAll(Specification<ShortUrl> spec, Pageable pageable);

    Optional<ShortUrl> findByShortKey(String shortKey);

    List<ShortUrl> findAllByIdIn(List<Long> ids);

    /** The same numbers as {@link #getUserStats}, across every link on the site. */
    @Query("""
            SELECT new com.darshangohil.urlshortener.domain.models.UserUrlStats(
                COUNT(su),
                COALESCE(SUM(su.clickCount), 0L),
                COALESCE(SUM(CASE WHEN su.disabled = false
                                   AND (su.expiresAt IS NULL OR su.expiresAt > :now)
                                  THEN 1L ELSE 0L END), 0L),
                COALESCE(SUM(CASE WHEN su.disabled = true THEN 1L ELSE 0L END), 0L))
            FROM ShortUrl su
            """)
    UserUrlStats getSiteStats(Instant now);

    /** Creation times since {@code since}, for the per-day chart; bucketed by the caller. */
    @Query("SELECT su.createdAt FROM ShortUrl su WHERE su.createdAt >= :since")
    List<Instant> findCreatedAtSince(Instant since);

    /** One aggregate query rather than loading the user's links to count them. */
    @Query("""
            SELECT new com.darshangohil.urlshortener.domain.models.UserUrlStats(
                COUNT(su),
                COALESCE(SUM(su.clickCount), 0L),
                COALESCE(SUM(CASE WHEN su.disabled = false
                                   AND (su.expiresAt IS NULL OR su.expiresAt > :now)
                                  THEN 1L ELSE 0L END), 0L),
                COALESCE(SUM(CASE WHEN su.disabled = true THEN 1L ELSE 0L END), 0L))
            FROM ShortUrl su
            WHERE su.createdBy.id = :userId
            """)
    UserUrlStats getUserStats(Long userId, Instant now);
}
