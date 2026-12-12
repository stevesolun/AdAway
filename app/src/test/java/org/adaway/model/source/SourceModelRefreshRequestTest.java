package org.adaway.model.source;

import static java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.adaway.db.entity.HostsSource;
import org.junit.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

import okhttp3.Request;

public class SourceModelRefreshRequestTest {
    private final ZonedDateTime fetchedAt = ZonedDateTime.now(ZoneOffset.UTC)
            .minusDays(1).truncatedTo(ChronoUnit.SECONDS);

    @Test
    public void newerDateFromCheckCannotValidateThePreviouslyFetchedBody() {
        HostsSource source = previouslyFetchedSource();
        // checkForUpdate records the new Last-Modified before the next GET.
        source.setOnlineModificationDate(fetchedAt.plusHours(1));

        Request request = SourceModel.getRequestFor(source).build();

        assertNull(request.header("If-Modified-Since"));
        assertTrue(request.cacheControl().noCache());
    }

    @Test
    public void fetchedBodyCanStillUseItsKnownValidators() {
        HostsSource source = previouslyFetchedSource();
        ZonedDateTime modifiedAt = fetchedAt.minusHours(1);
        source.setOnlineModificationDate(modifiedAt);
        source.setEntityTag("\"revision-a\"");

        Request request = SourceModel.getRequestFor(source).build();

        assertEquals(modifiedAt.format(RFC_1123_DATE_TIME), request.header("If-Modified-Since"));
        assertEquals("\"revision-a\"", request.header("If-None-Match"));
        assertFalse(request.cacheControl().noCache());
    }

    @Test
    public void aMatchingLabelCannotMoveAManualSourceOrReuseAnotherOriginsValidators() {
        String old = "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/hosts/light.txt";
        HostsSource source = previouslyFetchedSource();
        source.setLabel("HaGeZi Light");
        source.setUrl(old);
        source.setEntityTag("\"old-origin\"");
        source.setOnlineModificationDate(fetchedAt);
        Request request = SourceModel.getRequestFor(source).build();
        assertEquals(old, request.url().toString());
        assertEquals(old, source.getUrl());
        assertNull(request.header("If-None-Match"));
        assertNull(request.header("If-Modified-Since"));
    }

    @Test
    public void manualAndDirectorySourcesKeepTheirChosenDownloadLocations() {
        String old = "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/hosts/light.txt";
        HostsSource source = previouslyFetchedSource();
        source.setUrl(old);
        source.setLabel("My list");
        assertEquals(old, SourceModel.getRequestFor(source).build().url().toString());
        source.setLabel("HaGeZi Light");
        source.setFilterListId(42);
        assertEquals(old, SourceModel.getRequestFor(source).build().url().toString());
        source.setFilterListId(null);
        source.setRedirectEnabled(true);
        assertEquals(old, SourceModel.getRequestFor(source).build().url().toString());
        source.setRedirectEnabled(false);
        source.setAllowEnabled(true);
        assertEquals(old, SourceModel.getRequestFor(source).build().url().toString());
        source.setAllowEnabled(false);
        source.setUrl(old + "?custom=1");
        assertEquals(source.getUrl(), SourceModel.getRequestFor(source).build().url().toString());
    }

    private HostsSource previouslyFetchedSource() {
        HostsSource source = new HostsSource();
        source.setUrl("https://lists.example/hosts");
        source.setLocalModificationDate(fetchedAt);
        return source;
    }
}
