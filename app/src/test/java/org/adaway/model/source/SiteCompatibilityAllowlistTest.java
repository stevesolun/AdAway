package org.adaway.model.source;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.adaway.db.entity.HostListItem;
import org.adaway.db.entity.HostsSource;
import org.adaway.db.entity.ListType;
import org.adaway.db.entity.RuleKind;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class SiteCompatibilityAllowlistTest {
    @Test
    public void requiredDomainsProtectYnetFirstPartyBrowsingHosts() {
        List<String> domains = SiteCompatibilityAllowlist.REQUIRED_DOMAINS;

        assertTrue(domains.contains("ynet.co.il"));
        assertTrue(domains.contains("www.ynet.co.il"));
        assertTrue(domains.contains("images1.ynet.co.il"));
        assertTrue(domains.contains("ynet-pic1.yit.co.il"));
        assertTrue(domains.contains("vod-hls.ynethd.com"));
        assertTrue(domains.contains("vod-progressive.ynethd.com"));
    }

    @Test
    public void requiredDomainsStayNarrowAndDoNotAllowKnownTrackingHosts() {
        List<String> domains = SiteCompatibilityAllowlist.REQUIRED_DOMAINS;

        assertFalse(domains.contains("*.ynet.co.il"));
        assertFalse(domains.contains("stats.ynet.co.il"));
        assertFalse(domains.contains("p.ynet.co.il"));
        assertFalse(domains.contains("totalmedia2.ynet.co.il"));
        assertFalse(domains.contains("ynetbanneradmin.yit.co.il"));
        assertFalse(domains.contains("ynetads-10fd1.firebaseapp.com"));
    }

    @Test
    public void requiredDomainsHaveNoDuplicates() {
        List<String> domains = SiteCompatibilityAllowlist.REQUIRED_DOMAINS;
        Set<String> unique = new HashSet<>(domains);

        assertEquals(unique.size(), domains.size());
    }

    @Test
    public void buildItemCreatesEnabledUserAllowEntry() {
        HostListItem item = SiteCompatibilityAllowlist.buildItem("www.ynet.co.il");

        assertEquals("www.ynet.co.il", item.getHost());
        assertEquals(ListType.ALLOWED, item.getType());
        assertEquals(RuleKind.EXACT, item.getKind());
        assertEquals(HostsSource.USER_SOURCE_ID, item.getSourceId());
        assertTrue(item.isEnabled());
        assertEquals(0, item.getGeneration());
    }

    @Test
    public void ensureAllowlistCreatesUserSourceBeforeUserRows() throws Exception {
        String allowlist = compact(readRepoFile(
                "app/src/main/kotlin/org/adaway/model/source/SiteCompatibilityAllowlist.kt"));

        assertTrue(allowlist.contains("valsources=database.hostsSourceDao()"));
        assertTrue(allowlist.contains("sources.insert(userSource)"));
        int ensure = allowlist.indexOf("ensureUserSource(appContext,database)");
        int dao = allowlist.indexOf("valdao=database.hostsListItemDao()");
        assertTrue(ensure >= 0 && ensure < dao && dao < allowlist.indexOf("dao.insert(buildItem(domain))"));
    }

    @Test
    public void userSourceCreatedWithUserListCapabilities() throws Exception {
        String allowlist = compact(readRepoFile(
                "app/src/main/kotlin/org/adaway/model/source/SiteCompatibilityAllowlist.kt"));

        assertTrue(allowlist.contains("id=HostsSource.USER_SOURCE_ID"));
        assertTrue(allowlist.contains("url=HostsSource.USER_SOURCE_URL"));
        assertTrue(allowlist.contains("isAllowEnabled=true"));
        assertTrue(allowlist.contains("isRedirectEnabled=true"));
    }

    @Test
    public void databaseCreationSeedsSiteCompatibilityAllowlist() throws Exception {
        String appDatabase = compact(readRepoFile(
                "app/src/main/kotlin/org/adaway/db/AppDatabase.kt"));

        assertTrue(appDatabase.contains("WaTgSafetyAllowlist.ensureAllowlistSync(context)"
                + "SiteCompatibilityAllowlist.ensureAllowlistSync(context)"));
    }

    @Test
    public void appStartupBackfillsExistingDatabasesAndRefreshesRuntime() throws Exception {
        String application = compact(readRepoFile(
                "app/src/main/kotlin/org/adaway/AdAwayApplication.kt"));

        assertTrue(application.contains("if(SiteCompatibilityAllowlist."
                + "ensureAllowlistSync(this)){sourceModel.syncHostEntries()}"));
    }

    @Test
    public void defaultSubscriptionSeedsSiteCompatibilityBeforeReturning() throws Exception {
        String subscriber = compact(readRepoFile(
                "app/src/main/kotlin/org/adaway/ui/onboarding/DefaultListsSubscriber.kt"));

        assertTrue(subscriber.contains("WaTgSafetyAllowlist.ensureAllowlistSync(applicationContext)"
                + "SiteCompatibilityAllowlist.ensureAllowlistSync(applicationContext)"));
        int insert = subscriber.indexOf("hostsSourceDao.insertAll(toInsert)");
        assertTrue(insert >= 0 && insert < subscriber.indexOf("ensureAllowlists.run()"));
    }

    private static String readRepoFile(String relativePath) throws Exception {
        Path path = Paths.get(relativePath);
        if (!Files.exists(path)) {
            path = Paths.get("..", relativePath);
        }
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static String compact(String text) {
        return text.replaceAll("\\s+", "");
    }
}
