package com.tvbox.android44.data.remote;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import okhttp3.CipherSuite;
import okhttp3.ConnectionSpec;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class HttpClientsTest {

    @Test public void legacyAndroidAddsOnlyTheTwoEcdsaSuites() {
        ConnectionSpec standard = ConnectionSpec.MODERN_TLS;
        assertNotNull(standard.cipherSuites());
        List<CipherSuite> expected = new ArrayList<>(standard.cipherSuites());
        expected.add(CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA);
        expected.add(CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA);

        for (int api = 16; api <= 19; api++) {
            List<ConnectionSpec> specs = HttpClients.connectionSpecs(api);
            assertEquals(expected, specs.get(0).cipherSuites());
            assertEquals(standard.tlsVersions(), specs.get(0).tlsVersions());
            assertEquals(standard.supportsTlsExtensions(), specs.get(0).supportsTlsExtensions());
            assertEquals(Arrays.asList(ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT),
                    specs.subList(1, specs.size()));
        }
    }

    @Test public void newerAndroidKeepsTheStandardConnectionSpecs() {
        List<ConnectionSpec> expected = Arrays.asList(ConnectionSpec.MODERN_TLS,
                ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT);
        assertEquals(expected, HttpClients.connectionSpecs(20));
        assertEquals(expected, HttpClients.connectionSpecs(30));
    }
}
