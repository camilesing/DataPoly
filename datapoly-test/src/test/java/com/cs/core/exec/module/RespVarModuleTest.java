// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cs.common.exception.CommonException;
import com.cs.common.exception.ResponseErrorCode;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

/**
 * The resp module records into a per-execution {@link ScriptResponseOverride}: the four kinds of answer
 * (exit, text, redirect, status/headers on top of the engine's), the refused container headers, the
 * argument errors, and the debug summary.
 */
public class RespVarModuleTest {

    private static final Logger LOGGER = (Logger) LoggerFactory.getLogger(RespVarModule.class);

    private ScriptResponseOverride override;
    private RespVarModule resp;
    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();
    private Level previousLevel;

    @Before
    public void anExecution() {
        override = new ScriptResponseOverride();
        resp = new RespVarModule(override);
        previousLevel = LOGGER.getLevel();
        LOGGER.setLevel(Level.WARN);
        LOGGER.addAppender(lines);
        lines.start();
    }

    @After
    public void restore() {
        LOGGER.detachAppender(lines);
        LOGGER.setLevel(previousLevel);
    }

    @Test
    public void varModuleNameIsRespAndTheModuleHandsOutItsOverride() {
        Assert.assertEquals("resp", resp.getVarModuleName());
        Assert.assertSame(override, resp.override());
        Assert.assertEquals(ScriptResponseOverride.Kind.NONE, override.getKind());
        Assert.assertFalse(override.isExit());
        Assert.assertFalse(override.isRaw());
        Assert.assertEquals(200, override.effectiveStatus());
        Assert.assertTrue(override.getHeaders().isEmpty());
    }

    @Test
    public void exitRecordsTheScriptsAnswerAndNothingIsThrown() {
        resp.exit(4001, "insufficient balance", Map.of("due", 9));
        Assert.assertTrue(override.isExit());
        Assert.assertEquals(Integer.valueOf(4001), override.getExitCode());
        Assert.assertEquals("insufficient balance", override.getExitMessage());
        Assert.assertEquals(Map.of("due", 9), override.getExitData());
        Assert.assertFalse("exit is not a raw body: the entity is serialized and cached like any other",
                override.isRaw());
        Assert.assertEquals(200, override.effectiveStatus());
        // the two-argument spelling: no data
        resp.exit(4002, "gone");
        Assert.assertEquals(Integer.valueOf(4002), override.getExitCode());
        Assert.assertNull(override.getExitData());
        // exit after a status: the status stays
        resp.status(201);
        resp.exit(1, "created");
        Assert.assertEquals(201, override.effectiveStatus());
    }

    @Test
    public void textRecordsABodyWithItsContentTypeAndReplacesAnEarlierOne() {
        resp.text("<xml/>", "application/xml");
        Assert.assertTrue(override.isRaw());
        Assert.assertEquals(ScriptResponseOverride.Kind.TEXT, override.getKind());
        Assert.assertEquals("<xml/>", override.getTextBody());
        Assert.assertEquals("application/xml", override.getContentType());
        // the one-argument spelling: UTF-8 plain text
        resp.text("plain");
        Assert.assertEquals("text/plain; charset=UTF-8", override.getContentType());
        Assert.assertEquals("plain", override.getTextBody());
        // a status set before still applies, 200 otherwise
        Assert.assertEquals(200, override.effectiveStatus());
        resp.status(202);
        Assert.assertEquals(202, override.effectiveStatus());
    }

    /** A download: the bytes in memory, the filename made safe, the header in both spellings, the summary without content. */
    @Test
    public void downloadRecordsBytesWithASafeFilenameAndTheHeaderComposesBothSpellings() {
        resp.download("a,b\n".getBytes(java.nio.charset.StandardCharsets.UTF_8), "report.csv", "text/csv");
        Assert.assertTrue(override.isRaw());
        Assert.assertTrue(override.isDownload());
        Assert.assertEquals(ScriptResponseOverride.Kind.DOWNLOAD, override.getKind());
        Assert.assertEquals("report.csv", override.getDownloadFilename());
        Assert.assertEquals("text/csv", override.getContentType());
        Assert.assertArrayEquals("a,b\n".getBytes(java.nio.charset.StandardCharsets.UTF_8), override.getDownloadContent());
        Assert.assertEquals(4L, override.getDownloadSize());
        Assert.assertEquals("attachment; filename=\"report.csv\"", override.contentDisposition());
        // the text spelling with two arguments: UTF-8 plain text
        resp.download("plain", "note.txt");
        Assert.assertEquals("text/plain; charset=UTF-8", override.getContentType());
        Assert.assertArrayEquals("plain".getBytes(java.nio.charset.StandardCharsets.UTF_8), override.getDownloadContent());
        // the filename: the last path segment only, no control characters, quotes or asterisks; nothing left is download
        resp.download(new byte[0], "..\\..\\x/rep\"port*.csv");
        Assert.assertEquals("repport.csv", override.getDownloadFilename());
        resp.download(new byte[0], "  ");
        Assert.assertEquals("download", override.getDownloadFilename());
        Assert.assertEquals(ScriptResponseOverride.safeFilename(null), "download");
        // a non-ASCII name: the ASCII fallback beside the UTF-8 spelling (RFC 5987)
        resp.download(new byte[0], "报表.csv", "text/csv");
        Assert.assertEquals("报表.csv", override.getDownloadFilename());
        Assert.assertEquals("attachment; filename=\"__.csv\"; filename*=UTF-8''%E6%8A%A5%E8%A1%A8.csv",
                override.contentDisposition());
        // the summary names the file, its type and its size, never its content
        Map<String, Object> summary = override.summary();
        Assert.assertEquals("download", summary.get("kind"));
        Assert.assertEquals("报表.csv", summary.get("filename"));
        Assert.assertEquals("text/csv", summary.get("contentType"));
        Assert.assertEquals(0L, summary.get("size"));
        Assert.assertFalse(summary.toString(), summary.containsKey("body"));
        // a download with no content type of its own is octet-stream in the summary and the servlet's answer
        resp.download(new byte[]{1}, "bin");
        Assert.assertEquals("application/octet-stream", override.summary().get("contentType"));
        Assert.assertEquals(1L, override.getDownloadSize());
        // the getter answers a copy
        override.getDownloadContent()[0] = 9;
        Assert.assertEquals(1, override.getDownloadContent()[0]);
        // exit after a download wins, as after a text
        resp.exit(4001, "late");
        Assert.assertTrue(override.isExit());
        Assert.assertFalse(override.isDownload());
    }

    /** The size cap: over it an argument error before anything is recorded; 0 or less means no limit; read once, reloaded for the tests. */
    @Test
    public void aDownloadOverTheLimitIsRefusedAndTheLimitIsReadOnce() {
        try {
            RespVarModule.reloadMaxDownloadBytes();
            Assert.assertEquals("no container here: the default stands",
                    RespVarModule.DEFAULT_MAX_DOWNLOAD_BYTES, RespVarModule.maxDownloadBytes());
            com.cs.testing.ReflectionTestSupport.setStatic(RespVarModule.class, "maxDownloadBytes", 4L);
            try {
                resp.download(new byte[5], "big.bin");
                Assert.fail("five bytes over a limit of four");
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
                Assert.assertTrue(e.getMessage(), e.getMessage().contains(RespVarModule.MAX_DOWNLOAD_BYTES_KEY));
            }
            Assert.assertEquals("nothing was recorded", ScriptResponseOverride.Kind.NONE, override.getKind());
            resp.download(new byte[4], "at-the-limit.bin");
            Assert.assertTrue(override.isDownload());
            com.cs.testing.ReflectionTestSupport.setStatic(RespVarModule.class, "maxDownloadBytes", 0L);
            resp.download(new byte[5000], "no-limit.bin");
            Assert.assertEquals(5000L, override.getDownloadSize());
        } finally {
            RespVarModule.reloadMaxDownloadBytes();
        }
    }
    @Test
    public void redirectRecordsTheLocationWith302OrTheNamed3xx() {
        resp.redirect("/login");
        Assert.assertEquals(ScriptResponseOverride.Kind.REDIRECT, override.getKind());
        Assert.assertEquals("/login", override.getRedirectLocation());
        Assert.assertEquals(302, override.getRedirectStatus());
        Assert.assertEquals("the redirect's status is the response's", 302, override.effectiveStatus());
        resp.redirect("/moved", 301);
        Assert.assertEquals(301, override.getRedirectStatus());
        Assert.assertEquals(301, override.effectiveStatus());
        for (int bad : new int[]{200, 299, 309, 404}) {
            try {
                resp.redirect("/x", bad);
                Assert.fail("must be refused: " + bad);
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
        try {
            resp.redirect("");
            Assert.fail("an empty location must be refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
        try {
            resp.redirect(null, 302);
            Assert.fail("a null location must be refused");
        } catch (CommonException e) {
            Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
        }
    }

    @Test
    public void statusIsValidatedAndTheLastCallWins() {
        resp.status(404);
        Assert.assertEquals(Integer.valueOf(404), override.getStatus());
        resp.status(503);
        Assert.assertEquals(Integer.valueOf(503), override.getStatus());
        Assert.assertEquals(503, override.effectiveStatus());
        for (int bad : new int[]{99, 600, 0, -1}) {
            try {
                resp.status(bad);
                Assert.fail("must be refused: " + bad);
            } catch (CommonException e) {
                Assert.assertEquals(ResponseErrorCode.ERROR_INVALID_ARGUMENT, e.getCode());
            }
        }
        Assert.assertEquals("a refused status leaves the last valid one", Integer.valueOf(503), override.getStatus());
    }

    @Test
    public void headersAreRecordedAndTheContainerOnesAreRefusedWithOneWarnEach() {
        Assert.assertTrue(resp.header("X-Trace-Id", "abc"));
        Assert.assertTrue(resp.header("Cache-Control", "no-store"));
        Assert.assertEquals(Map.of("X-Trace-Id", "abc", "Cache-Control", "no-store"), override.getHeaders());
        // a second value of the same name replaces the first
        resp.header("Cache-Control", "max-age=60");
        Assert.assertEquals("max-age=60", override.getHeaders().get("Cache-Control"));
        for (String owned : ScriptResponseOverride.REFUSED_HEADERS) {
            Assert.assertFalse("refused: " + owned, resp.header(owned, "x"));
        }
        Assert.assertFalse("a null name is refused", resp.header(null, "x"));
        Assert.assertEquals(ScriptResponseOverride.REFUSED_HEADERS.size() + 1, lines.list.size());
        // the set has no order: every refused name is on some line, each line names the header it refused
        List<String> messages = new java.util.ArrayList<>();
        for (ILoggingEvent event : lines.list) {
            messages.add(event.getFormattedMessage());
        }
        for (String owned : ScriptResponseOverride.REFUSED_HEADERS) {
            Assert.assertTrue("a WARN names " + owned + ": " + messages,
                    messages.stream().anyMatch(m -> m.contains(owned)));
        }
        Assert.assertTrue("the null name is named too: " + messages,
                messages.stream().anyMatch(m -> m.contains("null")));
        Assert.assertEquals("the refused ones never landed", 2, override.getHeaders().size());
        try {
            override.getHeaders().put("X-Late", "x");
            Assert.fail("read-only");
        } catch (UnsupportedOperationException expected) {
            // expected
        }
    }

    @Test
    public void theSummaryDescribesTheKindWithoutMoreThanFourKilobytesOfBody() {
        Assert.assertEquals("none", override.summary().get("kind"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            big.append('x');
        }
        resp.text(big.toString(), "text/plain");
        Map<String, Object> summary = override.summary();
        Assert.assertEquals("text", summary.get("kind"));
        Assert.assertEquals(4096, ((String) summary.get("body")).length());
        Assert.assertEquals(Boolean.TRUE, summary.get("truncated"));
        Assert.assertEquals("text/plain", summary.get("contentType"));
        resp.exit(4001, "no");
        summary = override.summary();
        Assert.assertEquals("exit", summary.get("kind"));
        Assert.assertEquals(4001, summary.get("code"));
        Assert.assertEquals("no", summary.get("message"));
        resp.redirect("/x", 307);
        summary = override.summary();
        Assert.assertEquals("redirect", summary.get("kind"));
        Assert.assertEquals("/x", summary.get("location"));
        Assert.assertEquals(307, summary.get("status"));
    }

    @Test
    public void theRequestAttributeNameIsStableAndTheRefusedHeadersAreTheContainers() {
        Assert.assertTrue(ScriptResponseOverride.REQUEST_ATTRIBUTE.endsWith(".override"));
        Assert.assertEquals(java.util.Set.of("Content-Length", "Transfer-Encoding", "Host", "Connection"),
                ScriptResponseOverride.REFUSED_HEADERS);
    }
}
