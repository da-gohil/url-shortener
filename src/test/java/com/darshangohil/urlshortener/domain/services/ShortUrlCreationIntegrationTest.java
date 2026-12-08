package com.darshangohil.urlshortener.domain.services;

import com.darshangohil.urlshortener.domain.models.CreateShortUrlCmd;
import com.darshangohil.urlshortener.domain.repository.ShortUrlRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/** Creating a link against the real database, with the network check stubbed out. */
@SpringBootTest
class ShortUrlCreationIntegrationTest {

    @Autowired ShortUrlService shortUrlService;
    @Autowired ShortUrlRepository shortUrlRepository;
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
}
