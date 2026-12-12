package org.adaway.vpn.dns;

import static org.adaway.db.entity.ListType.ALLOWED;
import static org.adaway.db.entity.ListType.BLOCKED;
import static org.adaway.db.entity.ListType.REDIRECTED;
import static org.adaway.db.entity.RuleKind.EXACT;
import static org.adaway.db.entity.RuleKind.SUFFIX;
import static org.adaway.model.adblocking.AdBlockMethod.VPN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.adaway.AdAwayApplication;
import org.adaway.db.AppDatabase;
import org.adaway.db.dao.HostEntryDao;
import org.adaway.db.dao.HostListItemDao;
import org.adaway.db.dao.HostsSourceDao;
import org.adaway.db.entity.HostListItem;
import org.adaway.db.entity.HostsSource;
import org.adaway.db.entity.ListType;
import org.adaway.db.entity.RuleKind;
import org.adaway.helper.PreferenceHelper;
import org.adaway.model.adblocking.AdBlockMethod;
import org.adaway.model.source.SiteCompatibilityAllowlist;
import org.adaway.vpn.VpnSession;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.pcap4j.packet.IpPacket;
import org.pcap4j.packet.IpV4Packet;
import org.pcap4j.packet.IpV4Rfc791Tos;
import org.pcap4j.packet.Packet;
import org.pcap4j.packet.UdpPacket;
import org.pcap4j.packet.UnknownPacket;
import org.pcap4j.packet.namednumber.IpNumber;
import org.pcap4j.packet.namednumber.IpV4TosPrecedence;
import org.pcap4j.packet.namednumber.IpVersion;
import org.pcap4j.packet.namednumber.UdpPort;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.DClass;
import org.xbill.DNS.Flags;
import org.xbill.DNS.Message;
import org.xbill.DNS.Name;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.Section;
import org.xbill.DNS.Type;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@RunWith(AndroidJUnit4.class)
public class DnsPacketProxyRuntimeTruthTest {
    private AdAwayApplication application;
    private AppDatabase database;
    private HostEntryDao hostEntryDao;
    private HostListItemDao hostListItemDao;
    private HostsSourceDao hostsSourceDao;
    private AdBlockMethod originalMethod;
    private String suffixHost;
    private String childHost;
    private String exactBlockedHost;
    private String redirectedHost;
    private int testSourceId;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        application = (AdAwayApplication) context.getApplicationContext();
        originalMethod = PreferenceHelper.getAdBlockMethod(application);
        PreferenceHelper.setAbBlockMethod(application, VPN);
        database = AppDatabase.getInstance(application);
        hostEntryDao = database.hostEntryDao();
        hostListItemDao = database.hostsListItemDao();
        hostsSourceDao = database.hostsSourceDao();
        long uniqueSuffix = System.nanoTime();
        suffixHost = "dns-proxy-runtime-" + uniqueSuffix + ".invalid";
        childHost = "ads." + suffixHost;
        exactBlockedHost = "blocked." + suffixHost;
        redirectedHost = "redirect." + suffixHost;
        insertSource();
    }

    @After
    public void tearDown() {
        cleanup();
        PreferenceHelper.setAbBlockMethod(application, originalMethod);
    }

    @Test
    public void uninitializedProxyDoesNotForwardRequestsWithoutCheckingRules() throws Exception {
        RecordingEventLoop loop = new RecordingEventLoop();
        DnsPacketProxy proxy = DnsPacketTestFixtures.newFixedServerProxy(
                loop, InetAddress.getByName("192.0.2.53"));

        proxy.handleDnsRequest(buildDnsQueryPacket(childHost));

        assertEquals(0, loop.forwardedPackets);
        assertNull(loop.devicePacket);
    }

    @Test
    public void legacyPrivateRedirectFailsLocallyWithoutForwarding() throws Exception {
        insertHostListItem(redirectedHost, REDIRECTED, EXACT, "100.64.0.1");
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
        RecordingEventLoop loop = new RecordingEventLoop();
        DnsPacketProxy proxy = DnsPacketTestFixtures.newFixedServerProxy(
                loop, InetAddress.getByName("192.0.2.53"));
        proxy.initialize(application);
        proxy.handleDnsRequest(buildDnsQueryPacket(redirectedHost));
        assertEquals(0, loop.forwardedPackets);
        assertNotNull(loop.devicePacket);
        Message response = readDnsResponse(loop.devicePacket);
        assertEquals(org.xbill.DNS.Rcode.SERVFAIL, response.getRcode());
        assertEquals(0, response.getHeader().getCount(Section.ANSWER));
    }

    @Test
    public void mixedTrafficKeepsDecisionsIsolatedAcrossWarmCacheHits() throws Exception {
        insertHostListItem(suffixHost, BLOCKED, SUFFIX, null);
        String allowed = "allowed." + suffixHost;
        insertHostListItem(allowed, ALLOWED, EXACT, null);
        insertHostListItem(redirectedHost, REDIRECTED, EXACT, "9.9.9.9");
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
        RecordingEventLoop loop = new RecordingEventLoop();
        DnsPacketProxy proxy = DnsPacketTestFixtures.newFixedServerProxy(
                loop, InetAddress.getByName("192.0.2.53"));
        proxy.initialize(application);
        byte[][] packets = {
                buildDnsQueryPacket(childHost),
                buildDnsQueryPacket(allowed),
                buildDnsQueryPacket(redirectedHost)
        };
        boolean measure = "true".equals(InstrumentationRegistry.getArguments()
                .getString("adawayMeasureDns"));
        int warmup = measure ? 3000 : 3;
        long[] samples = new long[measure ? 12000 : 60];
        for (int i = 0; i < warmup + samples.length; i++) {
            int kind = i % packets.length;
            loop.devicePacket = null;
            loop.forwardedPacket = null;
            long start = System.nanoTime();
            proxy.handleDnsRequest(packets[kind]);
            if (i >= warmup) samples[i - warmup] = System.nanoTime() - start;
            if (kind == 1) {
                assertNotNull(loop.forwardedPacket);
                assertNull(loop.devicePacket);
            } else {
                assertNull(loop.forwardedPacket);
                assertNotNull(loop.devicePacket);
                Message response = readDnsResponse(loop.devicePacket);
                assertEquals(kind == 0 ? 0 : 1, response.getHeader().getCount(Section.ANSWER));
                assertEquals(kind == 0 ? 1 : 0, response.getHeader().getCount(Section.AUTHORITY));
            }
        }
        if (measure) {
            Arrays.sort(samples);
            android.util.Log.i("AdAwayDnsTiming", "Warm proxy (ns), no network: n=" + samples.length
                    + " p50=" + samples[samples.length / 2]
                    + " p95=" + samples[samples.length * 95 / 100]
                    + " p99=" + samples[samples.length * 99 / 100]);
        }
    }

    @Test
    public void sessionCountsOnlyBlockedRequestsNotRulesLookupsOrRedirects() throws Exception {
        String allowedHost = "allowed." + suffixHost;
        insertHostListItem(suffixHost, BLOCKED, SUFFIX, null);
        insertHostListItem(allowedHost, ALLOWED, EXACT, null);
        insertHostListItem(redirectedHost, REDIRECTED, EXACT, "93.184.216.34");
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
        VpnSession session = new VpnSession();
        RecordingEventLoop loop = new RecordingEventLoop();
        DnsPacketProxy proxy = new DnsPacketProxy(loop,
                new FixedDnsServerMapper(InetAddress.getByName("8.8.8.8")), session);
        proxy.initialize(application);
        proxy.handleDnsRequest(new byte[]{0, 1, 2});
        assertEquals(0, loop.forwardedPackets);
        proxy.handleDnsRequest(buildDnsQueryPacket(allowedHost));
        assertEquals(1, loop.forwardedPackets);
        assertNull(loop.devicePacket);
        proxy.handleDnsRequest(buildDnsQueryPacket(redirectedHost));
        assertEquals(1, loop.forwardedPackets);
        assertNotNull(loop.devicePacket);
        assertEquals(0L, session.getBlockedRequests());
        proxy.handleDnsRequest(buildDnsQueryPacket(childHost));
        assertBlockedResponse(loop.devicePacket);
        proxy.handleDnsRequest(buildDnsQueryPacket(childHost));
        assertEquals(2L, session.getBlockedRequests());
    }

    @Test
    public void dnsRequestForChildDomain_isBlockedByRuntimeSuffixRule() throws Exception {
        insertHostListItem(suffixHost, BLOCKED, SUFFIX, null);
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
        RecordingEventLoop eventLoop = new RecordingEventLoop();
        DnsPacketProxy proxy = new DnsPacketProxy(
                eventLoop,
                new FixedDnsServerMapper(InetAddress.getByName("8.8.8.8")));
        proxy.initialize(application);

        proxy.handleDnsRequest(buildDnsQueryPacket(childHost));

        assertEquals(0, eventLoop.forwardedPackets);
        assertNotNull(eventLoop.devicePacket);
        assertBlockedResponse(eventLoop.devicePacket);
    }

    @Test
    public void ynetCompatibilityAllowlistForwardsCoreHostsWithoutOpeningTrackingHosts()
            throws Exception {
        insertHostListItem("ynet.co.il", BLOCKED, SUFFIX, null);
        // Exercise the shipped compatibility rules without changing the user's source.
        for (String domain : SiteCompatibilityAllowlist.REQUIRED_DOMAINS) {
            insertHostListItem(domain, ALLOWED, EXACT, null);
        }
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
        InetAddress mappedDns = InetAddress.getByName("8.8.8.8");
        RecordingEventLoop allowedLoop = new RecordingEventLoop();
        DnsPacketProxy allowedProxy = new DnsPacketProxy(
                allowedLoop,
                new FixedDnsServerMapper(mappedDns));
        allowedProxy.initialize(application);

        allowedProxy.handleDnsRequest(buildDnsQueryPacket("www.ynet.co.il"));

        assertEquals(1, allowedLoop.forwardedPackets);
        assertNotNull(allowedLoop.forwardedPacket);
        assertEquals(mappedDns, allowedLoop.forwardedPacket.getAddress());
        assertNull(allowedLoop.devicePacket);

        RecordingEventLoop blockedLoop = new RecordingEventLoop();
        DnsPacketProxy blockedProxy = new DnsPacketProxy(
                blockedLoop,
                new FixedDnsServerMapper(mappedDns));
        blockedProxy.initialize(application);

        blockedProxy.handleDnsRequest(buildDnsQueryPacket("stats.ynet.co.il"));

        assertEquals(0, blockedLoop.forwardedPackets);
        assertNotNull(blockedLoop.devicePacket);
        assertBlockedResponse(blockedLoop.devicePacket);
    }

    @Test
    public void dnsRequestForExactBlockedDomain_isAnsweredLocallyWithoutForwarding()
            throws Exception {
        insertHostListItem(exactBlockedHost, BLOCKED, EXACT, null);
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
        RecordingEventLoop eventLoop = new RecordingEventLoop();
        DnsPacketProxy proxy = new DnsPacketProxy(
                eventLoop,
                new FixedDnsServerMapper(InetAddress.getByName("8.8.8.8")));
        proxy.initialize(application);

        proxy.handleDnsRequest(buildDnsQueryPacket(exactBlockedHost));

        assertEquals(0, eventLoop.forwardedPackets);
        assertNotNull(eventLoop.devicePacket);
        assertBlockedResponse(eventLoop.devicePacket);
    }

    @Test
    public void dnsRequestWithoutMatchingRule_isForwardedToMappedDns() throws Exception {
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
        InetAddress mappedDns = InetAddress.getByName("8.8.8.8");
        RecordingEventLoop eventLoop = new RecordingEventLoop();
        DnsPacketProxy proxy = new DnsPacketProxy(
                eventLoop,
                new FixedDnsServerMapper(mappedDns));
        proxy.initialize(application);

        proxy.handleDnsRequest(buildDnsQueryPacket("allowed." + suffixHost));

        assertEquals(1, eventLoop.forwardedPackets);
        assertNotNull(eventLoop.forwardedPacket);
        assertEquals(mappedDns, eventLoop.forwardedPacket.getAddress());
        assertEquals(53, eventLoop.forwardedPacket.getPort());
        assertTrue(eventLoop.forwardedPacket.getLength() > 0);
        assertNull(eventLoop.devicePacket);
    }

    @Test
    public void dnsRequestForRedirectedDomain_returnsSyntheticAnswerWithoutForwarding()
            throws Exception {
        String redirection = "93.184.216.34";
        insertHostListItem(redirectedHost, REDIRECTED, EXACT, redirection);
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
        RecordingEventLoop eventLoop = new RecordingEventLoop();
        DnsPacketProxy proxy = new DnsPacketProxy(
                eventLoop,
                new FixedDnsServerMapper(InetAddress.getByName("8.8.8.8")));
        proxy.initialize(application);

        proxy.handleDnsRequest(buildDnsQueryPacket(redirectedHost));

        assertEquals(0, eventLoop.forwardedPackets);
        assertNotNull(eventLoop.devicePacket);
        Message response = readDnsResponse(eventLoop.devicePacket);
        assertTrue(response.getHeader().getFlag(Flags.QR));
        assertEquals(Rcode.NOERROR, response.getRcode());
        assertEquals(1, response.getSectionArray(Section.ANSWER).length);
        Record answer = response.getSectionArray(Section.ANSWER)[0];
        assertTrue(answer instanceof ARecord);
        assertEquals(InetAddress.getByName(redirection), ((ARecord) answer).getAddress());
    }

    private void insertSource() {
        HostsSource source = new HostsSource();
        source.setLabel("DNS proxy runtime truth test");
        source.setUrl("https://example.invalid/" + suffixHost + ".txt");
        source.setEnabled(true);
        source.setAllowEnabled(true);
        source.setRedirectEnabled(true);
        hostsSourceDao.insert(source);
        testSourceId = hostsSourceDao.getByUrl(source.getUrl()).orElseThrow().getId();
    }

    private void insertHostListItem(
            String host, ListType type, RuleKind kind, String redirection) {
        HostListItem item = new HostListItem();
        item.setHost(host);
        item.setType(type);
        item.setKind(kind);
        item.setEnabled(true);
        item.setRedirection(redirection);
        item.setSourceId(testSourceId);
        item.setGeneration(hostEntryDao.getActiveGeneration());
        hostListItemDao.insert(item);
    }

    private void cleanup() {
        if (database == null || testSourceId == 0) return;
        hostListItemDao.clearSourceHosts(testSourceId);
        hostsSourceDao.getById(testSourceId).ifPresent(hostsSourceDao::delete);
        testSourceId = 0;
        hostEntryDao.sync();
        application.invalidateVpnRulesCache();
    }

    @Test
    public void cleanupPreservesExistingUserRules() {
        String domain = SiteCompatibilityAllowlist.REQUIRED_DOMAINS.get(0);
        HostListItem inserted = null;
        if (hostListItemDao.getHostId(domain).isEmpty()) {
            inserted = new HostListItem();
            inserted.setHost(domain);
            inserted.setType(ALLOWED);
            inserted.setKind(EXACT);
            inserted.setEnabled(true);
            inserted.setSourceId(HostsSource.USER_SOURCE_ID);
            hostListItemDao.insert(inserted);
            inserted.setId(hostListItemDao.getHostId(domain).orElseThrow());
        }
        try {
            List<Integer> before = hostListItemDao.getUserList().stream()
                    .map(HostListItem::getId).sorted().collect(Collectors.toList());
            cleanup();
            List<Integer> after = hostListItemDao.getUserList().stream()
                    .map(HostListItem::getId).sorted().collect(Collectors.toList());
            assertEquals("Only the unique test source may be removed.", before, after);
        } finally {
            if (inserted != null) {
                hostListItemDao.delete(inserted);
                hostEntryDao.sync();
                application.invalidateVpnRulesCache();
            }
        }
    }

    private static byte[] buildDnsQueryPacket(String host) throws Exception {
        Inet4Address clientAddress = (Inet4Address) InetAddress.getByName("192.0.2.10");
        Inet4Address fakeDnsAddress = (Inet4Address) InetAddress.getByName("192.0.2.2");
        Message query = Message.newQuery(
                Record.newRecord(Name.fromString(host + "."), Type.A, DClass.IN));
        UdpPacket.Builder udpBuilder = new UdpPacket.Builder()
                .srcPort(UdpPort.getInstance((short) 43210))
                .dstPort(UdpPort.DOMAIN)
                .srcAddr(clientAddress)
                .dstAddr(fakeDnsAddress)
                .correctChecksumAtBuild(true)
                .correctLengthAtBuild(true)
                .payloadBuilder(new UnknownPacket.Builder().rawData(query.toWire()));
        return new IpV4Packet.Builder()
                .version(IpVersion.IPV4)
                .tos(new IpV4Rfc791Tos.Builder()
                        .precedence(IpV4TosPrecedence.ROUTINE)
                        .build())
                .identification((short) 100)
                .ttl((byte) 64)
                .protocol(IpNumber.UDP)
                .srcAddr(clientAddress)
                .dstAddr(fakeDnsAddress)
                .payloadBuilder(udpBuilder)
                .correctChecksumAtBuild(true)
                .correctLengthAtBuild(true)
                .build()
                .getRawData();
    }

    private static Message readDnsResponse(IpPacket packet) throws IOException {
        UdpPacket udpPacket = (UdpPacket) packet.getPayload();
        Packet payload = udpPacket.getPayload();
        assertNotNull(payload);
        return new Message(payload.getRawData());
    }

    private static void assertBlockedResponse(IpPacket packet) throws IOException {
        Message response = readDnsResponse(packet);
        assertTrue(response.getHeader().getFlag(Flags.QR));
        assertEquals(Rcode.NOERROR, response.getRcode());
        assertEquals(0, response.getSectionArray(Section.ANSWER).length);
        assertEquals(1, response.getSectionArray(Section.AUTHORITY).length);
    }

    private static final class FixedDnsServerMapper extends DnsServerMapper {
        private final InetAddress dnsServer;

        private FixedDnsServerMapper(InetAddress dnsServer) {
            this.dnsServer = dnsServer;
        }

        @Override
        public Optional<InetAddress> getDnsServerFromFakeAddress(InetAddress fakeDnsAddress) {
            return Optional.of(dnsServer);
        }
    }

    private static final class RecordingEventLoop implements DnsPacketProxy.EventLoop {
        private int forwardedPackets;
        private DatagramPacket forwardedPacket;
        private IpPacket devicePacket;

        @Override
        public void forwardPacket(DatagramPacket packet) {
            forwardedPackets++;
            forwardedPacket = packet;
        }

        @Override
        public void forwardPacket(DatagramPacket packet, Consumer<byte[]> callback) {
            forwardedPackets++;
            forwardedPacket = packet;
        }

        @Override
        public void queueDeviceWrite(IpPacket packet) {
            devicePacket = packet;
        }
    }
}
