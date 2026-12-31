// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.executor;

import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * The alarm webhook client must not turn a redirect into a request the endpoint guard never saw:
 * the guard judges the configured URL once, a public webhook can still answer "302 → intranet".
 * Its webhook flavor also judges the address a hostname resolves to, right where the name turns
 * into a connection (the guard itself resolves nothing at save time).
 */
public class AlarmHttpRequestFactoryTest {

    private HttpServer webhook;
    private HttpServer intranet;
    private final AtomicInteger intranetHits = new AtomicInteger();
    private AlarmHttpRequestFactory factory;

    @Before
    public void setUp() throws IOException {
        intranet = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        intranet.createContext("/latest/meta-data", exchange -> {
            intranetHits.incrementAndGet();
            byte[] body = "secret".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(HttpStatus.OK.value(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        intranet.start();

        webhook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // the webhook answers with a redirect into the intranet / cloud metadata service
        webhook.createContext("/hook", exchange -> {
            exchange.getResponseHeaders().add("Location",
                    "http://127.0.0.1:" + intranet.getAddress().getPort() + "/latest/meta-data");
            exchange.sendResponseHeaders(HttpStatus.FOUND.value(), -1);
            exchange.close();
        });
        // and with a redirect that stays on its own host
        webhook.createContext("/moved", exchange -> {
            exchange.getResponseHeaders().add("Location", "/hook-final");
            exchange.sendResponseHeaders(HttpStatus.TEMPORARY_REDIRECT.value(), -1);
            exchange.close();
        });
        webhook.createContext("/hook-final", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(HttpStatus.OK.value(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        webhook.start();

        factory = new AlarmHttpRequestFactory();
    }

    @After
    public void tearDown() {
        webhook.stop(0);
        intranet.stop(0);
        factory.close();
    }

    private ResponseEntity<String> post(String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<byte[]> entity = new HttpEntity<>("{}".getBytes(StandardCharsets.UTF_8), headers);
        return new RestTemplate(factory).postForEntity(
                "http://127.0.0.1:" + webhook.getAddress().getPort() + path, entity, String.class);
    }

    @Test
    public void aRedirectToADisallowedHostIsNotFollowed() {
        ResponseEntity<String> response = post("/hook");

        assertEquals(HttpStatus.FOUND, response.getStatusCode());
        assertEquals("the client must never reach the redirect target", 0, intranetHits.get());
    }

    @Test
    public void aRedirectThatStaysOnTheWebhookHostIsStillFollowed() {
        ResponseEntity<String> response = post("/moved");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("ok", response.getBody());
    }

    /**
     * The save-time guard judges address literals only. The webhook client therefore also judges the
     * address it is about to connect to: a name that answers with loopback (or an intranet or a cloud
     * metadata address — the DNS-rebinding case) is refused on that very resolution, before any wire
     * traffic. The plain constructor stays reachable for callers that talk to their own cluster.
     */
    @Test
    public void webhookClientRefusesAHostThatResolvesToADisallowedAddress() {
        final AtomicInteger hits = new AtomicInteger();
        webhook.createContext("/probe", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(HttpStatus.OK.value(), -1);
            exchange.close();
        });
        AlarmHttpRequestFactory guarded = AlarmHttpRequestFactory.forWebhook();
        try {
            RestTemplate webhookClient = new RestTemplate(guarded);
            for (String host : new String[]{"127.0.0.1", "localhost"}) {
                try {
                    webhookClient.postForEntity("http://" + host + ":" + webhook.getAddress().getPort() + "/probe",
                            new HttpEntity<>("{}".getBytes(StandardCharsets.UTF_8)), String.class);
                    fail("the webhook client must refuse " + host);
                } catch (org.springframework.web.client.ResourceAccessException expected) {
                    assertNotNull(String.valueOf(expected.getCause()), expected.getCause());
                    assertTrue(String.valueOf(expected.getCause()),
                            expected.getCause() instanceof java.net.UnknownHostException);
                }
            }
            assertEquals("nothing reached the wire", 0, hits.get());

            // the plain flavor (node probes, the script http module) still reaches an intranet target
            ResponseEntity<String> plain = new RestTemplate(new AlarmHttpRequestFactory()).postForEntity(
                    "http://127.0.0.1:" + webhook.getAddress().getPort() + "/probe",
                    new HttpEntity<>("{}".getBytes(StandardCharsets.UTF_8)), String.class);
            assertEquals(HttpStatus.OK, plain.getStatusCode());
            assertEquals(1, hits.get());
        } finally {
            guarded.close();
        }
    }

    /** Every address of the answer is judged; one bad answer refuses the whole name. */
    @Test
    public void guardedResolverJudgesEveryResolvedAddress() throws Exception {
        AlarmHttpRequestFactory.GuardedDnsResolver publicOnly = resolving("203.0.113.10", "2001:db8::1");
        assertEquals(2, publicOnly.resolve("hooks.example.com").length);
        assertEquals("hooks.example.com", publicOnly.resolveCanonicalHostname("hooks.example.com"));

        for (String[] bad : new String[][]{
                {"127.0.0.1"}, {"10.0.0.5"}, {"172.28.0.40"}, {"192.168.1.5"}, {"169.254.169.254"},
                {"100.64.0.1"}, {"0.0.0.0"}, {"::1"}, {"::ffff:127.0.0.1"}, {"fc00::1"},
                {"203.0.113.10", "10.0.0.5"}}) {
            try {
                resolving(bad).resolve("hooks.example.com");
                fail("must be refused: " + java.util.Arrays.toString(bad));
            } catch (java.net.UnknownHostException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("hooks.example.com"));
            }
        }
    }

    private static AlarmHttpRequestFactory.GuardedDnsResolver resolving(String... addresses) throws Exception {
        java.net.InetAddress[] resolved = new java.net.InetAddress[addresses.length];
        for (int i = 0; i < addresses.length; i++) {
            resolved[i] = java.net.InetAddress.getByName(addresses[i]);
        }
        return new AlarmHttpRequestFactory.GuardedDnsResolver(new org.apache.hc.client5.http.DnsResolver() {
            @Override
            public java.net.InetAddress[] resolve(String host) {
                return resolved;
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        });
    }
}
