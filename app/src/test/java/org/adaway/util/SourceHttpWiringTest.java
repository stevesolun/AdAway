package org.adaway.util;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/** Complements the resolver/transport tests: guard the actual production client creation sites. */
public class SourceHttpWiringTest {
    // Match direct constructors in both Java and Kotlin, where there is no "new".
    private static final Pattern BARE_CLIENT =
            Pattern.compile("\\bOkHttpClient\\s*(?:\\.\\s*Builder\\s*)?\\(");

    @Test
    public void sourceBodiesGenericHeadAndGitMetadataAllUseTheGuardedClient() throws Exception {
        Path root = Paths.get("src/main");
        if (!Files.isDirectory(root)) root = Paths.get("app").resolve(root);
        String sources = new String(Files.readAllBytes(
                root.resolve("kotlin/org/adaway/model/source/SourceModel.kt")), StandardCharsets.UTF_8);
        String git = new String(Files.readAllBytes(
                root.resolve("kotlin/org/adaway/model/git/GitHostsJsonApiSource.kt")), StandardCharsets.UTF_8);
        assertTrue(sources.contains("cachedHttpClient = SourceHttpPolicy.newClientBuilder()"));
        assertTrue(sources.contains("getHttpClient().newCall(request)"));
        assertTrue(sources.contains("cachedHeadClient = SourceHttpPolicy.newClientBuilder()"));
        assertTrue(sources.contains("getHeadClient().newCall(request)"));
        assertTrue(sources.contains("GitHostsSource.getSource(url).getLastUpdate()"));
        assertTrue(git.contains("getLastUpdateFromApi(getCommitApiUrl())"));
        assertTrue(git.contains("client = SourceHttpPolicy.newClientBuilder().build()"));
        assertTrue(git.contains("return getLastUpdateFromApi(commitApiUrl, client)"));
        assertTrue(git.contains("Request.Builder().url(commitApiUrl).build()"));
        assertTrue(git.contains("client.newCall(request).execute().use"));
        assertTrue(git.contains("MetadataBody.read(body, MetadataBody.DETAIL_BYTES)"));
        assertFalse(BARE_CLIENT.matcher(sources).find());
        assertFalse(BARE_CLIENT.matcher(git).find());
    }
}
