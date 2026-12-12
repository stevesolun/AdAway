package org.adaway.vpn;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import javax.xml.parsers.DocumentBuilderFactory;

/** Source/manifest wiring guards, not substitutes for service or network runtime tests. */
public class LegacyVpnNetworkContractTest {
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private static final String SERVICE = "app/src/main/kotlin/org/adaway/vpn/VpnService.kt";

    @Test
    public void changeNetworkPermissionIsLegacyBoundedAndExistingDeletePermissionRemains()
            throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList permissions = factory.newDocumentBuilder().parse(new InputSource(new StringReader(
                read("app/src/main/AndroidManifest.xml")))).getElementsByTagName("uses-permission");
        int changeCount = 0;
        Element delete = null;
        for (int index = 0; index < permissions.getLength(); index++) {
            Element permission = (Element) permissions.item(index);
            String name = permission.getAttributeNS(ANDROID_NS, "name");
            if ("android.permission.CHANGE_NETWORK_STATE".equals(name)) {
                changeCount++;
                assertEquals("30", permission.getAttributeNS(ANDROID_NS, "maxSdkVersion"));
            }
            if ("android.permission.REQUEST_DELETE_PACKAGES".equals(name)) delete = permission;
        }
        assertEquals(1, changeCount);
        assertNotNull(delete);
        assertTrue(read("app/build.gradle").contains("minSdk = 26"));
    }

    @Test
    public void creationIsPassiveAndRequestedStartEntersForegroundBeforeRegistration()
            throws Exception {
        String source = read(SERVICE);
        String create = between(source, "override fun onCreate()", "override fun onStartCommand");
        assertFalse(create.contains("registerNetworkCallback()"));
        String start = between(source, "private fun startVpn()", "private fun stopVpn()");
        assertOrdered(start, "vpnRequested = true", "updateVpnStatus(STARTING)",
                "registerNetworkCallback()", "startWorker()");
        assertOrdered(start, "if (!updateVpnStatus(STARTING))",
                "throw IllegalStateException", "registerNetworkCallback()");
        String status = between(source, "private fun updateVpnStatus(status: VpnStatus): Boolean",
                "private fun getNotification");
        assertOrdered(status, "catch (e: Exception)", "return false", "return true");
        assertTrue(start.contains("catch (exception: RuntimeException)"));
        assertTrue(start.contains("stopVpn()"));
    }

    @Test
    public void explicitStopAndDestructionRetireCallbacksBeforeOtherTeardown() throws Exception {
        String source = read(SERVICE);
        String stop = between(source, "private fun stopVpn()", "fun waitForNetVpn()");
        assertOrdered(stop, "vpnRequested = false", "unregisterNetworkCallback()",
                "stopWorker()", "stopSelf()");
        String destroy = between(source, "override fun onDestroy()", "override fun onRevoke()");
        assertOrdered(destroy, "vpnRequested = false", "unregisterNetworkCallback()",
                "stopWorker()", "super.onDestroy()");
        String wait = between(source, "fun waitForNetVpn()", "private fun startWorker()");
        assertFalse("WAIT/reconnect must not release the request.",
                wait.contains("unregisterNetworkCallback"));
    }

    @Test
    public void freshMonitorPerStartAndAllWorkerIdentityGuardsRemain() throws Exception {
        String source = read(SERVICE);
        String register = between(source, "private fun registerNetworkCallback()",
                "private fun unregisterNetworkCallback()");
        assertOrdered(register, "if (networkCallbacksRegistered) return",
                "networkMonitor.close()", "networkMonitor = VpnNetworkMonitor(",
                "networkMonitor.register(", "networkCallbacksRegistered = true");
        assertTrue(source.contains("if (!vpnRequested || message.obj !== vpnWorker) return true"));
        String dispatch = between(source, "fun applyNetworkChange()", "private class MyHandler");
        assertOrdered(dispatch, "if (!vpnRequested)", "return", "getSelection()");
    }

    @Test
    public void underlyingMetadataAndDnsBindingUseTheSameWorkerSnapshot() throws Exception {
        String worker = read("app/src/main/kotlin/org/adaway/vpn/worker/VpnWorker.kt");
        assertTrue(worker.contains("private val upstreamNetwork: Network? = network"));
        assertTrue(worker.contains("dnsServerMapper::bindSocket"));
        assertTrue(worker.contains("DnsServerMapper(network, dnsServers)"));
        assertTrue(worker.contains("VpnBuilder.establish(vpnService, dnsServerMapper, upstreamNetwork)"));
        assertFalse(worker.contains(".setUnderlyingNetworks("));
        String builder = read("app/src/main/kotlin/org/adaway/vpn/worker/VpnBuilder.kt");
        assertOrdered(builder, "builder.setUnderlyingNetworks(",
                "arrayOf(upstreamNetwork!!)", ".establish()");
    }

    private static void assertOrdered(String source, String... tokens) {
        int previous = -1;
        for (String token : tokens) {
            int position = source.indexOf(token, previous + 1);
            assertTrue("Missing/out-of-order token: " + token, position > previous);
            previous = position;
        }
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + 1);
        assertTrue("Missing source boundaries", from >= 0 && to > from);
        return source.substring(from, to);
    }

    private static String read(String relativePath) throws Exception {
        Path root = Paths.get("").toAbsolutePath();
        if (root.getFileName().toString().equals("app")) root = root.getParent();
        return new String(Files.readAllBytes(root.resolve(relativePath)), StandardCharsets.UTF_8);
    }
}
