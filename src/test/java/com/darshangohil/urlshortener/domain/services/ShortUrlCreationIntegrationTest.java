package com.darshangohil.urlshortener.domain.services;

import com.darshangohil.urlshortener.support.TestcontainersConfiguration;
import org.springframework.context.annotation.Import;

import com.darshangohil.urlshortener.domain.entities.ShortUrl;
import com.darshangohil.urlshortener.domain.models.CreateShortUrlCmd;
import com.darshangohil.urlshortener.domain.repository.ShortUrlRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/** Creating a link against the real database, with the network check stubbed out. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ShortUrlCreationIntegrationTest {

    @Autowired ShortUrlService shortUrlService;
    @Autowired ShortUrlRepository shortUrlRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoBean UrlExistenceValidator urlExistenceValidator;

    private Long createdId;

    @AfterEach
    void cleanUp() {
        if (createdId != null) {
            shortUrlRepository.deleteById(createdId);
        }
    }

    @Test
    void theReachabilityCheckRunsWithoutHoldingATransaction() {
        var transactionOpenDuringCheck = new AtomicBoolean(true);
        when(urlExistenceValidator.isUrlExists(anyString())).thenAnswer(call -> {
            transactionOpenDuringCheck.set(TransactionSynchronizationManager.isActualTransactionActive());
            return true;
        });

        var created = shortUrlService.createShortUrl(new CreateShortUrlCmd("https://example.com/tx", null, null, null));
        createdId = created.id();

        assertThat(transactionOpenDuringCheck).isFalse();
        assertThat(shortUrlRepository.findByShortKey(created.shortKey())).isPresent();
    }

    @Test
    void aDuplicateKeyIsRecognisedAsACollisionByTheRealDatabase() {
        jdbcTemplate.update("INSERT INTO short_urls (short_key, original_url) VALUES ('dupKey1', 'https://example.com/')");
        createdId = jdbcTemplate.queryForObject("SELECT id FROM short_urls WHERE short_key = 'dupKey1'", Long.class);
        var duplicate = new ShortUrl();
        duplicate.setShortKey("dupKey1");
        duplicate.setOriginalUrl("https://example.com/other");
        duplicate.setIsPrivate(false);
        duplicate.setClickCount(0L);
        duplicate.setCreatedAt(Instant.now());

        assertThatThrownBy(() -> shortUrlRepository.save(duplicate))
                .isInstanceOfSatisfying(DataIntegrityViolationException.class,
                        e -> assertThat(ShortUrlService.isShortKeyCollision(e)).isTrue());
    }

    @Test
    void timestampsAreStoredAsTheInstantsTheAppWrote() {
        when(urlExistenceValidator.isUrlExists(anyString())).thenReturn(true);

        var created = shortUrlService.createShortUrl(new CreateShortUrlCmd("https://example.com/time", null, null, null));
        createdId = created.id();

        // read straight from the column, so a time-zone shift between app and database shows up
        OffsetDateTime expiresAt = jdbcTemplate.queryForObject(
                "SELECT expires_at FROM short_urls WHERE id = ?", OffsetDateTime.class, createdId);
        assertThat(expiresAt.toInstant()).isCloseTo(created.expiresAt(), within(1, ChronoUnit.SECONDS));
    }
}
