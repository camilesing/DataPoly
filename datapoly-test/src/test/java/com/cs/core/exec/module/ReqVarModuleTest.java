// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.exec.module;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.cs.common.consts.Constants;
import com.cs.testing.HutoolSpringStub;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * The req module's request reads over a {@link RequestView}: a header the request carried, the denylist
 * (fixed: Authorization, Cookie, the X-DATAPOLY- prefix; configurable through
 * {@code datapoly.script.req.blocked-headers}), the debug path without a request, and the client address.
 * The denylist is JVM-level state: every test restores it, and the configured-list test installs its
 * own container and reloads in a try/finally.
 */
public class ReqVarModuleTest {

    private static final Logger LOGGER = (Logger) LoggerFactory.getLogger(ReqVarModule.class);

    private final Map<String, List<String>> headers = new LinkedHashMap<>();
    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();
    private Level previousLevel;

    @Before
    public void aGatewayRequest() {
        headers.put("Accept", Collections.singletonList("application/json"));
        headers.put("X-Trace", Arrays.asList("a", "b"));
        headers.put("Authorization", Collections.singletonList("Bearer s3cret"));
        headers.put("Cookie", Collections.singletonList("SESSION=abc"));
        headers.put(Constants.REQUEST_HEADER_CLIENT_IP, Collections.singletonList("203.0.113.9"));
        headers.put(Constants.REQUEST_HEADER_TRACE_ID, Collections.singletonList("trace-1"));
        headers.put("X-DATAPOLY-Gateway-Token", Collections.singletonList("gt"));
        previousLevel = LOGGER.getLevel();
        LOGGER.setLevel(Level.WARN);
        LOGGER.addAppender(lines);
        lines.start();
    }

    @After
    public void restore() {
        LOGGER.detachAppender(lines);
        LOGGER.setLevel(previousLevel);
        ReqVarModule.reloadBlockedHeaders();
    }

    private ReqVarModule served(Map<String, Object> params, Object body) {
        return new ReqVarModule(params, RequestView.of("POST", "application/json", headers, "10.0.0.7", "203.0.113.9"),
                true, body);
    }

    @Test
    public void varModuleNameIsReq() {
        Assert.assertEquals("req", new ReqVarModule(new HashMap<>()).getVarModuleName());
    }

    @Test
    public void aCarriedHeaderIsReadWithEveryValueAndTheMethodAndContentType() {
        Map<String, Object> params = new HashMap<>();
        Map<String, Object> body = new HashMap<>();
        body.put("id", 1);
        ReqVarModule req = served(params, body);
        Assert.assertEquals("application/json", req.getHeader("Accept"));
        Assert.assertEquals("application/json", req.getHeader("accept"));
        Assert.assertEquals(Arrays.asList("a", "b"), req.getHeaderValues("X-Trace"));
        Assert.assertEquals("a", req.getHeader("X-Trace"));
        Assert.assertTrue(req.hasHeader("X-Trace"));
        Assert.assertNull(req.getHeader("X-Nope"));
        Assert.assertFalse(req.hasHeader("X-Nope"));
        Assert.assertEquals(Collections.emptyList(), req.getHeaderValues("X-Nope"));
        Assert.assertEquals("POST", req.getHttpMethod());
        Assert.assertEquals("application/json", req.getContentType());
        Assert.assertSame(body, req.getBody());
        Assert.assertEquals("10.0.0.7", req.getRemoteAddr());
        Assert.assertEquals("the gateway's address wins", "203.0.113.9", req.getClientIp());
    }

    @Test
    public void theFixedDenylistCoversCredentialsCookiesAndEveryDataPolyHeader() {
        ReqVarModule req = served(new HashMap<>(), null);
        for (String blocked : Arrays.asList("Authorization", "authorization", "Cookie", "COOKIE",
                Constants.REQUEST_HEADER_CLIENT_IP, Constants.REQUEST_HEADER_TRACE_ID, "X-DATAPOLY-Gateway-Token",
                "x-datapoly-anything")) {
            Assert.assertNull("blocked: " + blocked, req.getHeader(blocked));
            Assert.assertFalse("a blocked header cannot be probed: " + blocked, req.hasHeader(blocked));
            Assert.assertTrue(req.getHeaderValues(blocked).isEmpty());
        }
        // the names list leaves them out, so the script cannot learn they were there
        List<String> names = req.getHeaderNames();
        Assert.assertEquals(Arrays.asList("Accept", "X-Trace"), names);
        // the client address is still readable through its own method: display and audit, not the header
        Assert.assertEquals("203.0.113.9", req.getClientIp());
    }

    @Test
    public void oneWarnPerExecutionForABlockedHeaderAndNoneForACarriedOne() {
        ReqVarModule req = served(new HashMap<>(), null);
        req.getHeader("Authorization");
        req.getHeader("Cookie");
        req.getHeaderValues("Authorization");
        Assert.assertEquals("one WARN per execution, not one per call", 1, lines.list.size());
        Assert.assertTrue(lines.list.get(0).getFormattedMessage(), lines.list.get(0).getFormattedMessage()
                .contains("Authorization") && lines.list.get(0).getFormattedMessage().contains(ReqVarModule.BLOCKED_HEADERS_KEY));
        // a carried header and a missing one log nothing
        lines.list.clear();
        req.getHeader("Accept");
        req.getHeader("X-Nope");
        Assert.assertTrue(lines.list.isEmpty());
        // a second execution warns again: the flag is per module instance
        served(new HashMap<>(), null).getHeader("Cookie");
        Assert.assertEquals(1, lines.list.size());
    }

    @Test
    public void theClientAddressFallsBackToThePeerWithoutTheGatewayHeader() {
        ReqVarModule direct = new ReqVarModule(new HashMap<>(),
                RequestView.of("GET", null, Collections.emptyMap(), "198.51.100.4", null), true, null);
        Assert.assertEquals("198.51.100.4", direct.getClientIp());
        Assert.assertEquals("198.51.100.4", direct.getRemoteAddr());
        Assert.assertNull(direct.getContentType());
        Assert.assertTrue(direct.getHeaderNames().isEmpty());
        Assert.assertNull(direct.getBody());
    }

    @Test
    public void aDebugRunHasNoRequestAndAnswersNullForEveryRequestRead() {
        Map<String, Object> params = new HashMap<>();
        params.put("who", "bob");
        ReqVarModule debug = new ReqVarModule(params);
        Assert.assertNull(debug.getHttpMethod());
        Assert.assertNull(debug.getContentType());
        Assert.assertNull(debug.getHeader("Accept"));
        Assert.assertNull(debug.getHeader("Authorization"));
        Assert.assertNull(debug.getClientIp());
        Assert.assertNull(debug.getRemoteAddr());
        Assert.assertTrue(debug.getHeaderNames().isEmpty());
        Assert.assertTrue(debug.getHeaderValues("Accept").isEmpty());
        Assert.assertFalse(debug.hasHeader("Accept"));
        // nothing to warn about: there is no request, so no denied read happened
        Assert.assertTrue(lines.list.isEmpty());
        // the parameter table is the body on a debug run, and the parameter reads work as before
        Assert.assertSame(params, debug.getBody());
        Assert.assertEquals("bob", debug.getParam("who"));
        Assert.assertTrue(debug.hasParam("who"));
        debug.setParam("derived", 1);
        Assert.assertEquals(1, params.get("derived"));
    }

    /** F3: the files of a multipart body reach getFile / getFiles by part name; every other request and a debug run answer nothing. */
    @Test
    public void uploadedFilesAreReadByPartNameAndAbsentOnOtherRequests() throws Exception {
        byte[] content = "x,y".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        ScriptUploadedFile first = new ScriptUploadedFile("f", "a.csv", "text/csv", content);
        ScriptUploadedFile second = new ScriptUploadedFile("f", "b.csv", "text/csv", new byte[0]);
        Map<String, List<ScriptUploadedFile>> files = new LinkedHashMap<>();
        files.put("f", Arrays.asList(first, second));
        ReqVarModule upload = new ReqVarModule(new HashMap<>(),
                RequestView.of("POST", "multipart/form-data; boundary=x", headers, "10.0.0.7", null, files), true,
                Collections.emptyMap());

        Assert.assertSame(first, upload.getFile("f"));
        Assert.assertEquals(Arrays.asList(first, second), upload.getFiles("f"));
        Assert.assertNull("no file under that part name", upload.getFile("missing"));
        Assert.assertTrue(upload.getFiles("missing").isEmpty());
        // the file itself: the size, the display name, the content type, the bytes as a copy, the text
        ScriptUploadedFile file = upload.getFile("f");
        Assert.assertEquals(3L, file.getSize());
        Assert.assertEquals("a.csv", file.getFilename());
        Assert.assertEquals("text/csv", file.getContentType());
        Assert.assertEquals("f", file.getName());
        Assert.assertArrayEquals(content, file.bytes());
        Assert.assertEquals("x,y", file.text());
        Assert.assertEquals("x,y", file.text("UTF-8"));
        byte[] copy = file.bytes();
        copy[0] = 'z';
        Assert.assertEquals("a copy: what the script holds cannot change the file", "x,y", file.text());
        Assert.assertEquals("", second.text());
        Assert.assertEquals(0, second.bytes().length);
        try {
            file.text("no-such-charset");
            Assert.fail("an unknown charset is an argument error");
        } catch (IllegalArgumentException expected) {
            // Charset.forName's own refusal
        }
        Assert.assertFalse("the content never reaches the log or the debug panel", file.toString().contains("x,y"));
        // nothing of the servlet part survives: no stream, no transferTo, no write, no delete
        for (java.lang.reflect.Method method : ScriptUploadedFile.class.getMethods()) {
            Assert.assertFalse("no file system, no stream: " + method.getName(),
                    method.getName().equals("transferTo") || method.getName().equals("getInputStream")
                            || method.getName().equals("write") || method.getName().equals("delete"));
        }

        // a request that is not multipart, and a debug run: nothing
        ReqVarModule plain = served(new HashMap<>(), null);
        Assert.assertNull(plain.getFile("f"));
        Assert.assertTrue(plain.getFiles("f").isEmpty());
        ReqVarModule debug = new ReqVarModule(new HashMap<>());
        Assert.assertNull(debug.getFile("f"));
        Assert.assertTrue(debug.getFiles("f").isEmpty());
    }
    @Test
    public void theConfiguredDenylistExtendsTheFixedOneAndIsReadOnce() {
        // the list is JVM-level state loaded on first read: reload under this test's container, restore after
        ReqVarModule.reloadBlockedHeaders();
        Map<String, String> properties = new HashMap<>();
        properties.put(ReqVarModule.BLOCKED_HEADERS_KEY, "X-Internal, x-secret-*, ");
        try (HutoolSpringStub.Registration ignored = HutoolSpringStub.install(
                HutoolSpringStub.environment(properties))) {
            ReqVarModule req = served(new HashMap<>(), null);
            Assert.assertNull(req.getHeader("X-Internal"));
            Assert.assertNull(req.getHeader("X-Secret-Key"));
            Assert.assertTrue("a pattern with no wildcard is an exact name: " + req.getHeaderNames(),
                    req.getHeaderNames().contains("X-Trace"));
            Assert.assertNull("the fixed entries still hold", req.getHeader("Authorization"));
            Assert.assertEquals(Arrays.asList("Accept", "X-Trace"), req.getHeaderNames());
        }
    }

    @Test
    public void aViewCopiesTheHeadersAndHidesItsValuesFromToString() {
        Map<String, List<String>> mutable = new LinkedHashMap<>();
        List<String> values = new ArrayList<>(Collections.singletonList("one"));
        mutable.put("X-Late", values);
        RequestView view = RequestView.of("GET", "text/plain", mutable, "127.0.0.1", null);
        values.add("two");
        mutable.put("X-Added", Collections.singletonList("x"));
        Assert.assertEquals("a snapshot: later changes are not seen", Collections.singletonList("one"),
                view.getHeaderValues("X-Late"));
        Assert.assertFalse(view.hasHeader("X-Added"));
        Assert.assertEquals(RequestView.of("GET", "text/plain",
                Collections.singletonMap("X-Late", Collections.singletonList("one")), "127.0.0.1", null), view);
        Assert.assertEquals(view.hashCode(), RequestView.of("GET", "text/plain",
                Collections.singletonMap("X-Late", Collections.singletonList("one")), "127.0.0.1", null).hashCode());
        Assert.assertNotEquals(RequestView.EMPTY, view);
        try {
            view.getHeaderValues("X-Late").add("three");
            Assert.fail("the values are read-only");
        } catch (UnsupportedOperationException expected) {
            // expected
        }
        Assert.assertEquals(RequestView.EMPTY, RequestView.of(null));
        Assert.assertNull(RequestView.EMPTY.getMethod());
        Assert.assertTrue(RequestView.EMPTY.getHeaderNames().isEmpty());
        // the view never prints header values: it lands in the debug panel and the server log
        RequestView secret = RequestView.of("GET", null,
                Collections.singletonMap("Authorization", Collections.singletonList("Bearer s3cret")), "1.2.3.4", null);
        Assert.assertFalse(secret.toString().contains("s3cret"));
        Assert.assertTrue(secret.toString().contains("Authorization"));
    }

    @Test
    public void theParameterReadsAreUnchanged() {
        Map<String, Object> params = new HashMap<>();
        params.put("note", null);
        ReqVarModule req = served(params, null);
        Assert.assertNull(req.getParam("note"));
        Assert.assertTrue(req.hasParam("note"));
        Assert.assertFalse(req.hasParam("nope"));
        Assert.assertNull(req.getParam("nope"));
    }
}
