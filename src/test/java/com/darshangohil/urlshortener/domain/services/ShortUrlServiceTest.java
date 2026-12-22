package com.darshangohil.urlshortener.domain.services;

import com.darshangohil.urlshortener.ApplicationProperties;
import com.darshangohil.urlshortener.domain.entities.ShortUrl;
import com.darshangohil.urlshortener.domain.entities.User;
import com.darshangohil.urlshortener.domain.exception.ShortUrlNotFoundException;
import com.darshangohil.urlshortener.domain.exception.UnsafeUrlException;
import com.darshangohil.urlshortener.domain.models.AuditAction;
import com.darshangohil.urlshortener.domain.models.CachedLink;
import com.darshangohil.urlshortener.domain.models.CreateShortUrlCmd;
import com.darshangohil.urlshortener.domain.models.Role;
import com.darshangohil.urlshortener.domain.models.UpdateShortUrlCmd;
import com.darshangohil.urlshortener.domain.models.UpdateShortUrlCmd.Expiry;
import com.darshangohil.urlshortener.domain.repository.ShortUrlRepository;
import com.darshangohil.urlshortener.domain.repository.UserRepository;
import com.darshangohil.urlshortener.support.TestFixtures;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ShortUrlServiceTest {

    private ShortUrlRepository shortUrlRepository;
    private AuditLog auditLog;
    private UrlSafetyPolicy urlSafetyPolicy;
    private ClickCounter clickCounter;
    private LinkCache linkCache;
    private ShortUrlService service;

    private final User owner = TestFixtures.user(2L, "John Doe", Role.ROLE_USER);
    private final User stranger = TestFixtures.user(3L, "Jane Smith", Role.ROLE_USER);

    @BeforeEach
    void setUp() {
        shortUrlRepository = mock(ShortUrlRepository.class);
        // validateOriginalUrl off, so these tests never touch the network
        var properties = new ApplicationProperties("http://localhost:8080", 30, false, 10);
        auditLog = mock(AuditLog.class);
        urlSafetyPolicy = mock(UrlSafetyPolicy.class);
        clickCounter = mock(ClickCounter.class);
        linkCache = mock(LinkCache.class);
        service = new ShortUrlService(shortUrlRepository, new EntityMapper(), properties,
                mock(UrlExistenceValidator.class), mock(UserRepository.class), auditLog, urlSafetyPolicy,
                clickCounter, linkCache);
    }

    @Test
    void publicUrlResolvesForAnAnonymousVisitor() {
        givenStored(TestFixtures.shortUrl(1L, "pub001", false, owner));

        assertThat(service.accessOriginalUrl("pub001", null))
                .contains("https://example.com/pub001");
    }

    @Test
    void publicUrlResolvesForSomeoneOtherThanItsOwner() {
        // regression guard: the privacy check must key off isPrivate being TRUE, not
        // merely non-null, or every public link would lock to its creator
        givenStored(TestFixtures.shortUrl(1L, "pub001", false, owner));

        assertThat(service.accessOriginalUrl("pub001", stranger.getId()))
                .contains("https://example.com/pub001");
    }

    @Test
    void privateUrlResolvesForItsOwner() {
        givenStored(TestFixtures.shortUrl(1L, "prv001", true, owner));

        assertThat(service.accessOriginalUrl("prv001", owner.getId()))
                .contains("https://example.com/prv001");
    }

    @Test
    void privateUrlIsHiddenFromAnAnonymousVisitor() {
        givenStored(TestFixtures.shortUrl(1L, "prv001", true, owner));

        assertThat(service.accessOriginalUrl("prv001", null)).isEmpty();
    }

    @Test
    void privateUrlIsHiddenFromAnotherSignedInUser() {
        givenStored(TestFixtures.shortUrl(1L, "prv001", true, owner));

        assertThat(service.accessOriginalUrl("prv001", stranger.getId())).isEmpty();
    }

    @Test
    void aHiddenPrivateUrlIsNotCountedAsAClick() {
        var shortUrl = TestFixtures.shortUrl(1L, "prv001", true, owner);
        givenStored(shortUrl);

        service.accessOriginalUrl("prv001", stranger.getId());

        verify(clickCounter, never()).record(any());
    }

    @Test
    void aResolvedUrlCountsTheClick() {
        var shortUrl = TestFixtures.shortUrl(1L, "pub001", false, owner);
        givenStored(shortUrl);

        service.accessOriginalUrl("pub001", null);

        verify(clickCounter).record(1L);
    }

    @Test
    void aDisabledUrlDoesNotResolveEvenForItsOwner() {
        var shortUrl = TestFixtures.shortUrl(1L, "dis001", false, owner);
        shortUrl.setDisabled(true);
        givenStored(shortUrl);

        assertThat(service.accessOriginalUrl("dis001", owner.getId())).isEmpty();
        verify(clickCounter, never()).record(any());
    }

    @Test
    void setDisabledFlagsTheLink() {
        var shortUrl = givenById(TestFixtures.shortUrl(1L, "mine01", false, owner));

        assertThat(service.setDisabled(1L, true).disabled()).isTrue();
        assertThat(shortUrl.getDisabled()).isTrue();
        assertThat(service.setDisabled(1L, false).disabled()).isFalse();
        verify(linkCache, times(2)).evictAfterCommit("mine01");
    }

    // --- redirect cache --------------------------------------------------------------

    @Test
    void aCachedLinkResolvesWithoutTheDatabase() {
        given(linkCache.get("hot0001")).willReturn(Optional.of(
                new CachedLink(5L, "https://example.com/hot", false, null, false, null)));

        assertThat(service.accessOriginalUrl("hot0001", null)).contains("https://example.com/hot");
        verify(shortUrlRepository, never()).findByShortKey(any());
        verify(clickCounter).record(5L);
    }

    @Test
    void aMissLoadsFromTheDatabaseAndCachesTheLink() {
        givenStored(TestFixtures.shortUrl(1L, "pub001", false, owner));

        service.accessOriginalUrl("pub001", null);

        verify(linkCache).put("pub001", new CachedLink(1L, "https://example.com/pub001", false,
                owner.getId(), false, null));
    }

    @Test
    void aCachedPrivateLinkStaysHiddenFromStrangers() {
        given(linkCache.get("prv0001")).willReturn(Optional.of(
                new CachedLink(5L, "https://example.com/p", true, owner.getId(), false, null)));

        assertThat(service.accessOriginalUrl("prv0001", stranger.getId())).isEmpty();
        assertThat(service.accessOriginalUrl("prv0001", owner.getId())).contains("https://example.com/p");
    }

    @Test
    void expiredUrlDoesNotResolve() {
        var shortUrl = TestFixtures.shortUrl(1L, "old001", false, owner);
        shortUrl.setExpiresAt(Instant.now().minus(1, ChronoUnit.DAYS));
        givenStored(shortUrl);

        assertThat(service.accessOriginalUrl("old001", owner.getId())).isEmpty();
    }

    @Test
    void unknownKeyDoesNotResolve() {
        given(shortUrlRepository.findByShortKey("nope00")).willReturn(Optional.empty());

        assertThat(service.accessOriginalUrl("nope00", owner.getId())).isEmpty();
    }

    @Test
    void deleteRemovesTheGivenUrls() {
        // who may delete what is enforced by @PreAuthorize; see ShortUrlServiceSecurityTest
        var mine = TestFixtures.shortUrl(1L, "mine01", false, owner);
        given(shortUrlRepository.findAllByIdIn(List.of(1L))).willReturn(List.of(mine));

        service.deleteShortUrls(List.of(1L));

        verify(shortUrlRepository).deleteAll(List.of(mine));
        verify(linkCache).evictAfterCommit("mine01");
    }

    @Test
    void deletingNothingTouchesNothing() {
        service.deleteShortUrls(List.of());

        verify(shortUrlRepository, never()).deleteAll(any());
    }

    // --- editing (who may edit is covered by ShortUrlServiceSecurityTest) -------------

    @Test
    void updateChangesVisibility() {
        var shortUrl = givenById(TestFixtures.shortUrl(1L, "mine01", false, owner));

        service.updateShortUrl(1L, new UpdateShortUrlCmd(true, Expiry.KEEP, null));

        assertThat(shortUrl.getIsPrivate()).isTrue();
        verify(linkCache).evictAfterCommit("mine01");
    }

    @Test
    void keepLeavesTheExpiryAlone() {
        var shortUrl = givenById(TestFixtures.shortUrl(1L, "mine01", false, owner));
        Instant expiry = Instant.now().plus(3, ChronoUnit.DAYS);
        shortUrl.setExpiresAt(expiry);

        service.updateShortUrl(1L, new UpdateShortUrlCmd(false, Expiry.KEEP, 99));

        assertThat(shortUrl.getExpiresAt()).isEqualTo(expiry);
    }

    @Test
    void neverRemovesTheExpiry() {
        var shortUrl = givenById(TestFixtures.shortUrl(1L, "mine01", false, owner));
        shortUrl.setExpiresAt(Instant.now().minus(1, ChronoUnit.DAYS));

        var updated = service.updateShortUrl(1L, new UpdateShortUrlCmd(false, Expiry.NEVER, null));

        assertThat(shortUrl.getExpiresAt()).isNull();
        assertThat(updated.isExpired()).isFalse();
    }

    @Test
    void daysSetsANewExpiryFromNow() {
        var shortUrl = givenById(TestFixtures.shortUrl(1L, "mine01", false, owner));

        service.updateShortUrl(1L, new UpdateShortUrlCmd(false, Expiry.DAYS, 7));

        assertThat(shortUrl.getExpiresAt())
                .isCloseTo(Instant.now().plus(7, ChronoUnit.DAYS), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void aGuestLinkStaysPublicBecauseNobodyCouldOpenItOtherwise() {
        var guestUrl = givenById(TestFixtures.shortUrl(1L, "guest1", false, null));

        service.updateShortUrl(1L, new UpdateShortUrlCmd(true, Expiry.KEEP, null));

        assertThat(guestUrl.getIsPrivate()).isFalse();
    }

    // --- audit entries -----------------------------------------------------------------

    @Test
    void anEditIsAuditedWithWhatChanged() {
        var shortUrl = givenById(TestFixtures.shortUrl(1L, "mine01", false, owner));
        shortUrl.setExpiresAt(Instant.parse("2026-10-01T09:30:00Z"));

        service.updateShortUrl(1L, new UpdateShortUrlCmd(true, Expiry.NEVER, null));

        verify(auditLog).record(AuditAction.LINK_EDITED, 1L,
                "mine01: public → private; expiry 2026-10-01 09:30 UTC → never");
    }

    @Test
    void anEditThatChangesNothingSaysSo() {
        givenById(TestFixtures.shortUrl(1L, "mine01", false, owner));

        service.updateShortUrl(1L, new UpdateShortUrlCmd(false, Expiry.KEEP, null));

        verify(auditLog).record(AuditAction.LINK_EDITED, 1L, "mine01: no changes");
    }

    @Test
    void eachDeletedLinkGetsItsOwnEntry() {
        var a = TestFixtures.shortUrl(1L, "del001", false, owner);
        var b = TestFixtures.shortUrl(2L, "del002", false, owner);
        given(shortUrlRepository.findAllByIdIn(List.of(1L, 2L))).willReturn(List.of(a, b));

        service.deleteShortUrls(List.of(1L, 2L));

        verify(auditLog).record(AuditAction.LINK_DELETED, 1L, "del001 → https://example.com/del001");
        verify(auditLog).record(AuditAction.LINK_DELETED, 2L, "del002 → https://example.com/del002");
    }

    @Test
    void disablingAndEnablingAreAudited() {
        givenById(TestFixtures.shortUrl(1L, "mine01", false, owner));

        service.setDisabled(1L, true);
        service.setDisabled(1L, false);

        verify(auditLog).record(AuditAction.LINK_DISABLED, 1L, "mine01 → https://example.com/mine01");
        verify(auditLog).record(AuditAction.LINK_ENABLED, 1L, "mine01 → https://example.com/mine01");
    }

    @Test
    void resolvingALinkIsNotAudited() {
        givenStored(TestFixtures.shortUrl(1L, "pub001", false, owner));

        service.accessOriginalUrl("pub001", null);

        verifyNoInteractions(auditLog);
    }

    @Test
    void updatingAnUnknownIdIsNotFound() {
        given(shortUrlRepository.findById(9L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateShortUrl(9L, new UpdateShortUrlCmd(false, Expiry.KEEP, null)))
                .isInstanceOf(ShortUrlNotFoundException.class);
    }

    @Test
    void anUnsafeDestinationIsRefusedBeforeAnythingIsSaved() {
        willThrow(new UnsafeUrlException("nope")).given(urlSafetyPolicy).check("https://bad.example/");

        assertThatThrownBy(() -> service.createShortUrl(
                new CreateShortUrlCmd("https://bad.example/", false, null, null)))
                .isInstanceOf(UnsafeUrlException.class);
        verify(shortUrlRepository, never()).save(any());
    }

    @Test
    void aSafeDestinationIsSaved() {
        service.createShortUrl(new CreateShortUrlCmd("https://example.com/", false, null, null));

        verify(urlSafetyPolicy).check("https://example.com/");
        verify(shortUrlRepository).save(any());
    }

    @Test
    void generatedKeysAreSevenUrlSafeCharacters() {
        assertThat(ShortUrlService.generateRandomShortKey())
                .matches("[A-Za-z0-9]{7}");
    }

    @Test
    void aKeyCollisionRetriesWithAFreshKey() {
        List<String> triedKeys = new ArrayList<>();
        given(shortUrlRepository.save(any())).willAnswer(invocation -> {
            triedKeys.add(invocation.<ShortUrl>getArgument(0).getShortKey());
            if (triedKeys.size() == 1) {
                throw shortKeyCollision();
            }
            return invocation.getArgument(0);
        });

        var created = service.createShortUrl(new CreateShortUrlCmd("https://example.com/", false, null, null));

        assertThat(triedKeys).hasSize(2).doesNotHaveDuplicates();
        assertThat(created.shortKey()).isEqualTo(triedKeys.get(1));
    }

    @Test
    void givesUpAfterThreeCollisionsInARow() {
        given(shortUrlRepository.save(any())).willThrow(shortKeyCollision());

        assertThatThrownBy(() -> service.createShortUrl(
                new CreateShortUrlCmd("https://example.com/", false, null, null)))
                .isInstanceOf(DataIntegrityViolationException.class);
        verify(shortUrlRepository, times(3)).save(any());
    }

    @Test
    void otherConstraintViolationsAreNotRetried() {
        given(shortUrlRepository.save(any())).willThrow(new DataIntegrityViolationException("fk",
                new ConstraintViolationException("fk", null, "fk_short_urls_users")));

        assertThatThrownBy(() -> service.createShortUrl(
                new CreateShortUrlCmd("https://example.com/", false, null, null)))
                .isInstanceOf(DataIntegrityViolationException.class);
        verify(shortUrlRepository, times(1)).save(any());
    }

    private static DataIntegrityViolationException shortKeyCollision() {
        return new DataIntegrityViolationException("duplicate key",
                new ConstraintViolationException("duplicate key", null, "short_urls_short_key_key"));
    }

    private ShortUrl givenById(ShortUrl shortUrl) {
        given(shortUrlRepository.findById(shortUrl.getId())).willReturn(Optional.of(shortUrl));
        return shortUrl;
    }

    private void givenStored(ShortUrl shortUrl) {
        given(shortUrlRepository.findByShortKey(shortUrl.getShortKey()))
                .willReturn(Optional.of(shortUrl));
    }
}
