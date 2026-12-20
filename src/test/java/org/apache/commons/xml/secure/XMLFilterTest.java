/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.commons.xml.secure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import javax.xml.XMLConstants;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.ContentHandler;
import org.xml.sax.DTDHandler;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLFilter;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.EntityResolver2;
import org.xml.sax.helpers.AttributesImpl;
import org.xml.sax.helpers.DefaultHandler;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * {@link XMLFilter} products of the secure factory: the input document is parsed by a secure reader (never a self-provisioned permissive one), and the
 * transformation runs on the resolver floor, so neither an external entity in the input nor a stylesheet's runtime {@code document()} fetches. The
 * unconfigured controls prove both vectors leak without the securing. The {@code Templates} overload doubles as a regression test for handing the factory a
 * wrapped {@code Templates}.
 */
@Tag("trax")
class XMLFilterTest {

    /**
     * Parent reader that drives itself, the shape a caller hands the filter when the source document does not come from an {@code InputSource}.
     *
     * <p>
     * Records the first registration of each callback because a TrAX provider can replace the handlers while reading the input.
     * </p>
     */
    private static final class SelfDrivenParent extends XMLFilterImpl {

        final Map<Class<?>, Object> firstHandlers = new HashMap<>();

        Map<Class<?>, Object> handlersAtParse;

        final List<InputSource> parsed = new ArrayList<>();

        @Override
        public boolean getFeature(final String name) {
            // Accept the namespace probes implementations make on a SAXSource reader; there is no parent to delegate to.
            return "http://xml.org/sax/features/namespaces".equals(name);
        }

        @Override
        public Object getProperty(final String name) {
            return null;
        }

        @Override
        public void parse(final InputSource input) throws SAXException {
            // Registrations made after input processing starts are too late for this parse.
            handlersAtParse = new HashMap<>(firstHandlers);
            parsed.add(input);
            // Minimal well-formed document for the transformation to consume; no real parser behind this parent.
            final ContentHandler handler = getContentHandler();
            handler.startDocument();
            handler.startElement("", "root", "root", new AttributesImpl());
            handler.endElement("", "root", "root");
            handler.endDocument();
        }

        @Override
        public void setContentHandler(final ContentHandler handler) {
            firstHandlers.putIfAbsent(ContentHandler.class, handler);
            super.setContentHandler(handler);
        }

        @Override
        public void setDTDHandler(final DTDHandler handler) {
            firstHandlers.putIfAbsent(DTDHandler.class, handler);
            super.setDTDHandler(handler);
        }

        @Override
        public void setEntityResolver(final EntityResolver resolver) {
            firstHandlers.putIfAbsent(EntityResolver.class, resolver);
            super.setEntityResolver(resolver);
        }

        @Override
        public void setErrorHandler(final ErrorHandler handler) {
            firstHandlers.putIfAbsent(ErrorHandler.class, handler);
            super.setErrorHandler(handler);
        }

        @Override
        public void setFeature(final String name, final boolean value) {
        }

        @Override
        public void setProperty(final String name, final Object value) {
        }
    }

    /**
     * Copies the input through unchanged, so external-entity content in the input would surface in the filter's output.
     */
    private static final String IDENTITY_XSLT = "<xsl:stylesheet version=\"1.0\" xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\">\n"
            + "  <xsl:template match=\"/\"><xsl:copy-of select=\".\"/></xsl:template>\n"
            + "</xsl:stylesheet>";

    private static final String LABEL_DOCUMENT = "<!DOCTYPE root SYSTEM 'urn:labels'><root>&label;</root>";

    /**
     * Asserts no SAXException is buried beneath the thrown one, proving {@code parse} rethrows originals instead of re-wrapping them.
     */
    private static void assertNotReWrapped(final SAXException thrown) {
        for (Throwable cause = causeOf(thrown); cause != null; cause = causeOf(cause)) {
            assertFalse(cause instanceof SAXException, "original SAXException should be rethrown, not re-wrapped: " + thrown);
        }
    }

    /**
     * Follows {@link SAXException#getException()} where present: Android's SAXException does not link the embedded exception into {@code getCause()}.
     */
    private static Throwable causeOf(final Throwable throwable) {
        if (throwable instanceof SAXException && ((SAXException) throwable).getException() != null) {
            return ((SAXException) throwable).getException();
        }
        return throwable.getCause();
    }

    private static String entityPayload() {
        return "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE root [\n"
                + "  <!ENTITY xxe SYSTEM \"" + AttackTestSupport.resourceUrl("referenced.txt") + "\">\n"
                + "]>\n"
                + AttackTestSupport.xmlBody("&xxe;") + "\n";
    }

    private static String filterAndCapture(final XMLFilter filter, final String input) throws Exception {
        final StringBuilder text = new StringBuilder();
        filter.setContentHandler(AttackTestSupport.capturingHandler(text));
        filter.parse(new InputSource(new StringReader(input)));
        return text.toString();
    }

    /**
     * Sets a permissive parent on the unconfigured filter on Android so Xalan's {@code TrAXFilter} uses it instead of self-provisioning an Expat reader on
     * which it enables {@code namespace-prefixes}, a feature Android's libexpat accepts but fails on mid-parse. The parent stays permissive (no floor), so the
     * leak these controls assert still occurs.
     */
    private static void setPermissiveParentOnAndroid(final XMLFilter filter) {
        if (AttackTestSupport.IS_ANDROID) {
            filter.setParent(AttackTestSupport.permissiveReader());
        }
    }

    @Test
    void secureFilterDoesNotLeakDocument() throws Exception {
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.resourceSource("with-document.xsl"));
        assertFalse(filterAndCapture(filter, "<root/>").contains(AttackTestSupport.LEAKED_MARKER), "document() through XMLFilter leaked");
    }

    @Test
    void secureFilterDoesNotLeakDocumentOnRepeatedParse() throws Exception {
        // One Transformer drives every parse of a filter, so the floor has to hold on the second parse as it did on the first.
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.resourceSource("with-document.xsl"));
        assertFalse(filterAndCapture(filter, "<root/>").contains(AttackTestSupport.LEAKED_MARKER), "document() leaked on the first parse");
        assertFalse(filterAndCapture(filter, "<root/>").contains(AttackTestSupport.LEAKED_MARKER), "document() leaked on the second parse");
    }

    @Test
    void secureFilterDoesNotLeakExternalEntity() throws Exception {
        // The f003 vector: with no caller-set parent, the input must be parsed by a secure reader, not a self-provisioned permissive one.
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        assertFalse(filterAndCapture(filter, entityPayload()).contains(AttackTestSupport.LEAKED_MARKER), "external entity through XMLFilter leaked");
    }

    @Test
    void secureFilterDoesNotReWrapParseError() throws Exception {
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        filter.setContentHandler(AttackTestSupport.capturingHandler(new StringBuilder()));
        filter.setErrorHandler(AttackTestSupport.STRICT_REPORTER);
        final SAXException e = assertThrows(SAXException.class, () -> filter.parse(new InputSource(new StringReader("<root>"))));
        assertNotReWrapped(e);
        // Reusing the parent after a failed parse must still report to the caller's ErrorHandler.
        assertNotReWrapped(assertThrows(SAXException.class, () -> filter.parse(new InputSource(new StringReader("<root>")))));
    }

    @Test
    void secureFilterFromTemplatesDoesNotLeakDocument() throws Exception {
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final Templates templates = factory.newTemplates(AttackTestSupport.resourceSource("with-document.xsl"));
        assertNotNull(templates, "stylesheet failed to compile");
        final XMLFilter filter = factory.newXMLFilter(templates);
        assertFalse(filterAndCapture(filter, "<root/>").contains(AttackTestSupport.LEAKED_MARKER), "document() through XMLFilter(Templates) leaked");
    }

    /**
     * Checks that an already attached parent sees resolver changes. A plain resolver receives the absolute JAR URL, and an extended resolver
     * receives the original arguments. A declined request must return to the parent for its own fallback policy.
     *
     * @throws Exception if filter creation or resolution fails.
     */
    @Test
    void secureFilterForwardsToCurrentResolver() throws Exception {
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final SelfDrivenParent parent = new SelfDrivenParent();
        filter.setParent(parent);
        final EntityResolver2 resolver = assertInstanceOf(EntityResolver2.class, parent.getEntityResolver());
        final String base = "jar:file:/lib/a.jar!/dir/doc.xml";
        final InputSource supplied = new InputSource("file:/mapped.dtd");
        filter.setEntityResolver((publicId, systemId) -> {
            assertEquals("public", publicId);
            assertEquals("jar:file:/lib/a.jar!/dir/my%20info.dtd", systemId);
            return supplied;
        });
        assertNull(resolver.getExternalSubset("root", base));
        assertSame(supplied, resolver.resolveEntity("name", "public", base, "my info.dtd"));
        filter.setEntityResolver(new DefaultHandler2() {
            @Override
            public InputSource getExternalSubset(final String name, final String baseURI) {
                assertEquals("root", name);
                assertEquals(base, baseURI);
                return supplied;
            }

            @Override
            public InputSource resolveEntity(final String name, final String publicId, final String baseURI, final String systemId) {
                assertEquals("name", name);
                assertEquals("public", publicId);
                assertEquals(base, baseURI);
                assertEquals("my info.dtd", systemId);
                return supplied;
            }
        });
        assertSame(supplied, resolver.getExternalSubset("root", base));
        assertSame(supplied, resolver.resolveEntity("name", "public", base, "my info.dtd"));
        filter.setEntityResolver((publicId, systemId) -> null);
        assertNull(resolver.resolveEntity("name", "public", base, "my info.dtd"));
        filter.setEntityResolver(null);
        assertNull(resolver.getExternalSubset("root", base));
        assertNull(resolver.resolveEntity("name", "public", base, "my info.dtd"));
    }

    @Test
    void secureFilterKeepsAResolverTheCallersTemplatesSet() throws Exception {
        final Templates compiled = TransformerFactory.newInstance().newTemplates(AttackTestSupport.resourceSource("with-document.xsl"));
        // A caller's own Templates that configures the Transformer it hands out, the shape Apache CXF's XSLTJaxbProvider builds.
        final Templates callers = new Templates() {

            @Override
            public Properties getOutputProperties() {
                return compiled.getOutputProperties();
            }

            @Override
            public Transformer newTransformer() throws TransformerConfigurationException {
                final Transformer transformer = compiled.newTransformer();
                transformer.setURIResolver((href, base) -> new StreamSource(new StringReader("<opted-in>resolver-applied</opted-in>")));
                return transformer;
            }
        };
        final String output = filterAndCapture(SaxSurfaceTestSupport.secureFactory().newXMLFilter(callers), "<root/>");
        assertTrue(output.contains("resolver-applied"), "the resolver the caller's Templates set must answer document()");
        assertFalse(output.contains(AttackTestSupport.LEAKED_MARKER), "the real resource must not be fetched");
    }

    @Test
    void secureFilterParsesWithoutAnInputSource() throws Exception {
        // A SAXSource carrying only the filter unmarshals as parse((InputSource) null): the input comes from the parent, and implementations that dereference
        // the InputSource the filter passes on must still get one.
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final SelfDrivenParent parent = new SelfDrivenParent();
        filter.setParent(parent);
        filter.setContentHandler(new DefaultHandler());
        filter.parse((InputSource) null);
        final InputSource substituted = parent.parsed.get(0);
        assertNotNull(substituted, "the parent must be handed an InputSource, not the caller's null");
        assertEquals(SecureXMLFilter.NO_INPUT_SYSTEM_ID, substituted.getSystemId(), "the substituted InputSource must carry the placeholder system id");
    }

    /**
     * Checks that a filter can reuse the reader it created after a second filter borrowed that reader and failed during entity resolution.
     * The first filter must still resolve the same document with its own resolver.
     *
     * @throws Exception if filter creation or either parse with the first filter fails.
     */
    @Test
    void secureFilterReclaimsItsParentAfterFailedParse() throws Exception {
        Assumptions.assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat skips external DTDs");
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final Templates templates = factory.newTemplates(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final XMLFilter first = factory.newXMLFilter(templates);
        first.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("<!ENTITY label 'original'>")));
        assertEquals("original", filterAndCapture(first, LABEL_DOCUMENT));
        final XMLReader parent = first.getParent();
        assertNotNull(parent);
        final XMLFilter second = factory.newXMLFilter(templates);
        second.setParent(parent);
        second.setErrorHandler(AttackTestSupport.STRICT_REPORTER);
        final List<String> requests = new ArrayList<>();
        second.setEntityResolver((publicId, systemId) -> {
            requests.add(systemId);
            throw new SAXException("Cannot supply the labels");
        });
        assertThrows(SAXException.class, () -> filterAndCapture(second, LABEL_DOCUMENT));
        assertEquals(Collections.singletonList("urn:labels"), requests);
        assertEquals("original", filterAndCapture(first, LABEL_DOCUMENT));
        assertSame(parent, first.getParent());
    }

    /**
     * Checks that a filter with no answer for an entity still gets the secure parent's empty replacement, even when another filter
     * sharing the reader supplies text for the same entity. The surrounding text must survive both parses.
     *
     * @param decline whether to install a resolver that returns {@code null} or leave the filter without a resolver.
     * @throws Exception if filter creation or parsing fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void secureFilterReclaimsParentFallback(final boolean decline) throws Exception {
        Assumptions.assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat skips external general entities");
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final Templates templates = factory.newTemplates(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final XMLReader parent = SecureSAXParserFactory.newNSXMLReader();
        final XMLFilter filter = factory.newXMLFilter(templates);
        filter.setParent(parent);
        final List<String> requests = new ArrayList<>();
        if (decline) {
            filter.setEntityResolver((publicId, systemId) -> {
                requests.add(systemId);
                return null;
            });
        }
        final XMLFilter other = factory.newXMLFilter(templates);
        other.setParent(parent);
        other.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("label")));
        final String input = "<!DOCTYPE root [<!ENTITY label SYSTEM 'urn:label'>]><root>before-&label;-after</root>";
        assertEquals("before-label-after", filterAndCapture(other, input));
        assertEquals("before--after", filterAndCapture(filter, input));
        assertEquals(decline ? Collections.singletonList("urn:label") : Collections.emptyList(), requests);
    }

    /**
     * Clears the parent's callbacks or attaches a second filter between parses. Checks that the original filter reclaims all three callbacks
     * before the parent starts parsing and leaves the content handler to the transformer.
     * The self-driven parent also exercises the system ID overload without opening a resource.
     *
     * @param clear whether to clear the callbacks or replace them with another filter.
     * @throws Exception if filter creation or parsing fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void secureFilterReinstallsParentCallbacks(final boolean clear) throws Exception {
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final XMLFilter filter = factory.newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final SelfDrivenParent parent = new SelfDrivenParent();
        filter.setParent(parent);
        filter.setContentHandler(new DefaultHandler());
        filter.parse((InputSource) null);

        if (clear) {
            parent.setEntityResolver(null);
            parent.setDTDHandler(null);
            parent.setErrorHandler(null);
        } else {
            factory.newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT)).setParent(parent);
        }
        parent.firstHandlers.clear();
        filter.parse("urn:test:document");
        assertEquals("urn:test:document", parent.parsed.get(1).getSystemId());
        assertSame(filter, parent.handlersAtParse.get(EntityResolver.class));
        assertSame(filter, parent.handlersAtParse.get(DTDHandler.class));
        assertSame(filter, parent.handlersAtParse.get(ErrorHandler.class));
        assertNotSame(filter, parent.handlersAtParse.get(ContentHandler.class));
    }

    @Test
    void secureFilterRethrowsHandlerSAXException() throws Exception {
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final SAXException handlerFailure = new SAXException("handler failure");
        filter.setContentHandler(new DefaultHandler() {
            /**
             * Always throws {@link SAXException}.
             *
             * @throws SAXException Thrown on every invocation.
             */
            @Override
            public void startDocument() throws SAXException {
                throw handlerFailure;
            }
        });
        filter.setErrorHandler(AttackTestSupport.STRICT_REPORTER);
        final SAXException e = assertThrows(SAXException.class, () -> filter.parse(new InputSource(new StringReader("<root/>"))));
        // Xalan wraps the handler's exception in its own SAXParseException, so assert on the chain: the original must be present and no TrAX wrapper above it.
        boolean found = false;
        for (Throwable cause = e; cause != null; cause = causeOf(cause)) {
            assertFalse(cause instanceof TransformerException, "handler failure should not come back wrapped in TrAX exceptions: " + e);
            found |= cause == handlerFailure;
        }
        assertTrue(found, "the handler's own SAXException should surface in the cause chain: " + e);
    }

    @Test
    void secureFilterRoutesEntityResolverToParent() throws Exception {
        // The filter forwards the caller's resolver to the secure parent so the caller can opt a specific entity in.
        Assumptions.assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat does not resolve the external general entity here");
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        filter.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("resolved-by-caller")));
        final String output = filterAndCapture(filter, entityPayload());
        assertTrue(output.contains("resolved-by-caller"), "caller-set EntityResolver should opt the external entity in through the parent");
        assertFalse(output.contains(AttackTestSupport.LEAKED_MARKER), "the real external resource must not be fetched");
        // A second parse reuses the automatically created parent.
        final String repeated = filterAndCapture(filter, entityPayload());
        assertTrue(repeated.contains("resolved-by-caller"), "caller-set EntityResolver should still be reached on a repeated parse");
        assertFalse(repeated.contains(AttackTestSupport.LEAKED_MARKER), "the real external resource must not be fetched on a repeated parse");
    }

    /**
     * Checks that each filter uses its own resolver when two filters take turns using one reader, directly or through a third filter.
     * Registering the callbacks only in {@link XMLFilter#setParent(XMLReader)} made all three parses return the second filter's label.
     *
     * @param chained whether to insert another XML filter between the two filters and the shared reader.
     * @throws Exception if filter creation or parsing fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void secureFiltersSharingParentUseOwnResolvers(final boolean chained) throws Exception {
        Assumptions.assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat skips external DTDs");
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final Templates templates = factory.newTemplates(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final XMLReader reader = SecureSAXParserFactory.newNSXMLReader();
        final XMLReader parent;
        if (chained) {
            final XMLFilter intermediate = factory.newXMLFilter(templates);
            intermediate.setParent(reader);
            parent = intermediate;
        } else {
            parent = reader;
        }
        final XMLFilter first = factory.newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final XMLFilter second = factory.newXMLFilter(templates);
        first.setParent(parent);
        second.setParent(parent);
        first.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("<!ENTITY label 'A'>")));
        second.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("<!ENTITY label 'B'>")));
        assertEquals("A", filterAndCapture(first, LABEL_DOCUMENT));
        assertEquals("B", filterAndCapture(second, LABEL_DOCUMENT));
        assertEquals("A", filterAndCapture(first, LABEL_DOCUMENT));
    }

    /**
     * Checks that a resolver installed before the filter creates its own parent can supply an external subset for a DOCTYPE without a system ID.
     * The entity in that subset must be available to the transformation.
     *
     * @throws Exception if the filter cannot parse or transform the document.
     */
    @Test
    void secureFilterUsesExternalSubset() throws Exception {
        Assumptions.assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat does not request an external subset");
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final XMLFilter filter = factory.newXMLFilter(factory.newTemplates(AttackTestSupport.streamSource(IDENTITY_XSLT)));
        final String document = "https://example.test/dir/doc.xml";
        filter.setEntityResolver(new DefaultHandler2() {
            @Override
            public InputSource getExternalSubset(final String name, final String baseURI) {
                assertEquals("root", name);
                assertEquals(document, baseURI);
                return new InputSource(new StringReader("<!ENTITY value 'from-subset'>"));
            }
        });
        final InputSource input = new InputSource(new StringReader("<!DOCTYPE root><root>&value;</root>"));
        input.setSystemId(document);
        assertEquals("from-subset", AttackTestSupport.captureCharacters(filter, input));
    }

    /**
     * Checks that attaching a parent still registers the callbacks immediately and leaves its content handler for the transformer to set.
     * Detaching the parent must allow the next parse to provision a new reader.
     *
     * @throws Exception if filter creation or parsing fails.
     */
    @Test
    void secureFilterWiresCallbacksToParent() throws Exception {
        final XMLFilter filter = SaxSurfaceTestSupport.secureFactory().newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        final SelfDrivenParent parent = new SelfDrivenParent();
        filter.setParent(parent);
        assertSame(filter, parent.getEntityResolver());
        assertSame(filter, parent.getDTDHandler());
        assertSame(filter, parent.getErrorHandler());
        assertNull(parent.getContentHandler());
        filter.setParent(null);
        assertNull(filter.getParent());
        assertEquals("fresh", filterAndCapture(filter, "<root>fresh</root>"));
        assertInstanceOf(SecureXMLReader.class, filter.getParent());
        assertTrue(parent.parsed.isEmpty());
    }

    @Test
    void unconfiguredFilterLeaksDocument() throws Exception {
        final SAXTransformerFactory factory = (SAXTransformerFactory) TransformerFactory.newInstance();
        final XMLFilter filter = factory.newXMLFilter(AttackTestSupport.resourceSource("with-document.xsl"));
        setPermissiveParentOnAndroid(filter);
        assertTrue(filterAndCapture(filter, "<root/>").contains(AttackTestSupport.LEAKED_MARKER),
                "unconfigured XMLFilter should resolve document()");
    }

    @Test
    void unconfiguredFilterLeaksExternalEntity() throws Exception {
        // Android's platform parser does not resolve the input's external general entity in this path, so the vector cannot be demonstrated there; the secure
        // counterpart still runs on Android and must not leak.
        Assumptions.assumeFalse(AttackTestSupport.IS_ANDROID, "Android's Expat does not resolve the external general entity here");
        final SAXTransformerFactory factory = (SAXTransformerFactory) TransformerFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, false);
        final XMLFilter filter = factory.newXMLFilter(AttackTestSupport.streamSource(IDENTITY_XSLT));
        assertTrue(filterAndCapture(filter, entityPayload()).contains(AttackTestSupport.LEAKED_MARKER),
                "unconfigured XMLFilter should resolve the input's external entity");
    }
}
