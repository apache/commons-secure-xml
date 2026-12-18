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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

import javax.xml.transform.Source;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.XMLFilterImpl;

/**
 * Tests the two untrusted inputs {@code getAssociatedStylesheet} handles: the document it scans, and the href the {@code xml-stylesheet} PI names.
 *
 * <p>
 * The scan parses the prolog, where a {@code DOCTYPE} with an external subset is processed before the root element. Apache Xalan runs it on a reader the
 * engine provisions itself, ignoring one passed in a {@link SAXSource} (XALANJ-2849), and the JDK's XSLTC did the same before 8u162; the wrapper hands those a
 * {@code DOMSource} it pre-parsed through a secure {@code DocumentBuilder}, so the external DTD resolves to empty instead of being fetched.
 * </p>
 *
 * <p>
 * The href is attacker-controlled content, so the wrapper routes it through the same floor as any other content-named reference: unresolved by default,
 * fetched only where a caller's {@code URIResolver} opts it in. Compiling the returned Source is the one documented use of this method, so returning it live
 * would be handing back a URI the document chose. Tagged {@code trax}, so it runs on the stock JDK, Apache Xalan, Saxon, and the Android runtime.
 * </p>
 */
@Tag("trax")
class AssociatedStylesheetTest {

    /**
     * Creates a document with a known base URI so providers can pass either the relative or the absolute href to the resolver.
     *
     * @param hrefs Stylesheet references in document order.
     * @return A document with one processing instruction per reference.
     */
    private static Source document(final String... hrefs) {
        final StringBuilder xml = new StringBuilder();
        for (final String href : hrefs) {
            xml.append("<?xml-stylesheet type='text/xsl' href='").append(href).append("'?>");
        }
        return new StreamSource(new StringReader(xml.append("<root/>").toString()), "file:/styles/input.xml");
    }

    private static TransformerFactory secureFactory() {
        final TransformerFactory factory = SecureTransformerFactory.newInstance();
        factory.setErrorListener(AttackTestSupport.STRICT_REPORTER);
        return factory;
    }

    /**
     * Checks that a provider can select one stylesheet or combine several without treating the result's base URI as another processing instruction.
     *
     * @param first Whether the caller resolves the first reference.
     * @param second Whether the caller resolves the second reference.
     * @throws TransformerConfigurationException If scanning the document fails.
     */
    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void secureGetAssociatedStylesheetHandlesMultipleMatches(final boolean first, final boolean second) throws TransformerConfigurationException {
        final TransformerFactory provider = TransformerFactory.newInstance();
        final TransformerFactory factory = SecureTransformerFactory.secure(provider);
        factory.setErrorListener(AttackTestSupport.STRICT_REPORTER);
        final List<String> lookups = new ArrayList<>();
        factory.setURIResolver((href, base) -> {
            lookups.add(href);
            final boolean allow = href.endsWith("first.xsl") ? first : second;
            return allow ? new StreamSource(new StringReader(AttackTestSupport.xsltBody("<resolved/>")), "file:/other/resolved.xsl") : null;
        });
        final Source associated = factory.getAssociatedStylesheet(document("first.xsl", "second.xsl"), null, null, null);
        assertNotNull(associated);
        // Xalan and XSLTC select the last match. Saxon cannot form a usable composite if a match has no system ID to import.
        final boolean expected = SaxonProvider.isSaxon(provider.getClass()) ? first && second : second;
        assertEquals(expected, associated.getSystemId() != null);
        assertFalse(lookups.isEmpty());
        assertTrue(lookups.stream().allMatch(href -> href.endsWith("first.xsl") || href.endsWith("second.xsl")), lookups::toString);
    }

    @Test
    void secureGetAssociatedStylesheetIgnoresExternalDtd() throws TransformerConfigurationException {
        // The prolog declares an unreachable external DTD; the secure scan resolves it to empty rather than fetching it, so the lookup completes instead of
        // throwing. The PI is found, and its href is floored, so what comes back names no URI.
        final Source associated = secureFactory()
                .getAssociatedStylesheet(AttackTestSupport.resourceSource("associated-stylesheet.xml"), null, null, null);
        assertNotNull(associated, "expected the associated stylesheet PI to be found");
        assertNull(associated.getSystemId(), "the PI href must not come back as a live URI: " + associated.getSystemId());
    }

    @Test
    void secureGetAssociatedStylesheetIgnoresExternalDtdWithCallerReader() throws Exception {
        // Same scan through a SAXSource carrying a caller-supplied secure reader. Xalan and Java 8 XSLTC drop that reader, so this shape has to be pre-parsed
        // like the reader-less one rather than passed through.
        final SAXSource source = new SAXSource(SecureSAXParserFactory.newInstance().newSAXParser().getXMLReader(),
                new InputSource(AttackTestSupport.resourceUrl("associated-stylesheet.xml").toString()));
        final Source associated = secureFactory().getAssociatedStylesheet(source, null, null, null);
        assertNotNull(associated, "expected the associated stylesheet PI to be found");
        assertNull(associated.getSystemId(), "the PI href must not come back as a live URI: " + associated.getSystemId());
    }

    @Test
    void secureGetAssociatedStylesheetOptsInThroughResolver() throws TransformerConfigurationException {
        // A caller resolver is consulted for the href exactly as for any other reference. What comes back names the opted-in stylesheet rather than nothing,
        // which is what separates an opt-in from the floored default; the floor still reparses it through a secure reader, so the shape is its own.
        final StreamSource opted = new StreamSource(AttackTestSupport.resourceUrl("included.xsl").toString());
        final TransformerFactory factory = secureFactory();
        factory.setURIResolver((href, base) -> href != null && href.endsWith("included.xsl") ? opted : null);
        final Source associated = factory
                .getAssociatedStylesheet(AttackTestSupport.resourceSource("associated-stylesheet-plain.xml"), null, null, null);
        assertNotNull(associated, "expected the associated stylesheet PI to be found");
        assertNotNull(associated.getSystemId(), "an opted-in href must resolve to the caller's stylesheet, not to the empty default");
        assertTrue(associated.getSystemId().endsWith("included.xsl"), "unexpected associated stylesheet: " + associated.getSystemId());
    }

    /**
     * Checks that a single processing instruction causes one lookup and that the returned stylesheet still transforms the document. The resolver may
     * retain the original URI, supply a different base for relative references, or omit the system ID entirely.
     *
     * @param systemId The system ID the resolver assigns to the in-memory stylesheet.
     * @throws TransformerException If the stylesheet cannot be located, compiled or applied.
     */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"file:/styles/theme.xsl", "file:/other/resolved.xsl"})
    void secureGetAssociatedStylesheetPreservesResolvedContent(final String systemId) throws TransformerException {
        final TransformerFactory factory = secureFactory();
        final List<String> lookups = new ArrayList<>();
        factory.setURIResolver((href, base) -> {
            lookups.add(href);
            return href.endsWith("theme.xsl") ? new StreamSource(new StringReader(AttackTestSupport.xsltBody("<resolved/>")), systemId) : null;
        });
        final Source associated = factory.getAssociatedStylesheet(document("theme.xsl"), null, null, null);
        assertEquals(1, lookups.size(), lookups::toString);
        assertNotNull(associated);
        assertEquals(systemId, associated.getSystemId());
        final StringWriter result = new StringWriter();
        factory.newTemplates(associated).newTransformer().transform(AttackTestSupport.streamSource("<root/>"), new StreamResult(result));
        assertTrue(result.toString().contains("<resolved"), result::toString);
    }

    /**
     * Checks that a caller can authorize a different URI without opening a stream. Saxon wraps the resolved source when the href selects a fragment.
     *
     * @param href The processing instruction's stylesheet reference.
     * @throws TransformerConfigurationException If scanning the document fails.
     */
    @ParameterizedTest
    @ValueSource(strings = {"theme.xsl", "theme.xsl#part"})
    void secureGetAssociatedStylesheetPreservesResolvedUri(final String href) throws TransformerConfigurationException {
        final TransformerFactory factory = secureFactory();
        final List<String> lookups = new ArrayList<>();
        final String mapped = "file:/other/resolved.xsl";
        factory.setURIResolver((uri, base) -> {
            lookups.add(uri);
            return uri.endsWith(href) ? new StreamSource(mapped) : null;
        });
        final Source associated = factory.getAssociatedStylesheet(document(href), null, null, null);
        assertEquals(1, lookups.size(), lookups::toString);
        assertNotNull(associated);
        assertEquals(mapped, associated.getSystemId());
    }

    /**
     * Checks that the stylesheet uses the resolver's reader even when the provider installs its own reader during the scan. The reader and the input
     * stream supply different stylesheets so the transformation identifies which one was compiled.
     *
     * @throws TransformerException If the stylesheet cannot be located, compiled or applied.
     */
    @Test
    void secureGetAssociatedStylesheetPreservesResolverReader() throws TransformerException {
        final XMLReader reader = new XMLFilterImpl(SecureSAXParserFactory.newNSXMLReader()) {
            @Override
            public void parse(final InputSource input) throws IOException, SAXException {
                super.parse(AttackTestSupport.inputSource(AttackTestSupport.xsltBody("<fromReader/>")));
            }
        };
        final SAXSource stylesheet = new SAXSource(reader, AttackTestSupport.inputSource(AttackTestSupport.xsltBody("<fromStream/>")));
        stylesheet.setSystemId("file:/other/resolved.xsl");
        final TransformerFactory factory = secureFactory();
        final List<String> lookups = new ArrayList<>();
        factory.setURIResolver((href, base) -> {
            lookups.add(href);
            return stylesheet;
        });
        final Source associated = factory.getAssociatedStylesheet(document("theme.xsl"), null, null, null);
        assertEquals(1, lookups.size(), lookups::toString);
        assertSame(reader, stylesheet.getXMLReader());
        final StringWriter result = new StringWriter();
        factory.newTemplates(associated).newTransformer().transform(AttackTestSupport.streamSource("<root/>"), new StreamResult(result));
        assertTrue(result.toString().contains("<fromReader"), result::toString);
    }

    /**
     * Checks that the selected stylesheet survives title filtering. Xalan resolves both candidates before discarding the one with the wrong title.
     *
     * @param title The title to select from the document.
     * @throws TransformerConfigurationException If scanning the document fails.
     */
    @ParameterizedTest
    @ValueSource(strings = {"first", "second"})
    void secureGetAssociatedStylesheetRespectsTitle(final String title) throws TransformerConfigurationException {
        final String xml = "<?xml-stylesheet type='text/xsl' href='first.xsl' title='first'?>"
                + "<?xml-stylesheet type='text/xsl' href='second.xsl' title='second'?><root/>";
        final TransformerFactory factory = secureFactory();
        final List<String> lookups = new ArrayList<>();
        factory.setURIResolver((href, base) -> {
            lookups.add(href);
            final String name = href.endsWith("first.xsl") ? "first" : "second";
            return new StreamSource(new StringReader(AttackTestSupport.xsltBody("<resolved/>")), "file:/other/mapped-" + name + ".xsl");
        });
        final Source associated = factory.getAssociatedStylesheet(new StreamSource(new StringReader(xml), "file:/styles/input.xml"), null, title, null);
        assertNotNull(associated);
        assertEquals("file:/other/mapped-" + title + ".xsl", associated.getSystemId());
        assertEquals(1, lookups.stream().filter(href -> href.endsWith(title + ".xsl")).count(), lookups::toString);
    }

    @Test
    void secureGetAssociatedStylesheetReturnsStylesheet() throws TransformerConfigurationException {
        // Positive control: a plain document with no DOCTYPE is scanned end to end and its PI found, with the href floored.
        final Source associated = secureFactory()
                .getAssociatedStylesheet(AttackTestSupport.resourceSource("associated-stylesheet-plain.xml"), null, null, null);
        assertNotNull(associated, "expected the associated stylesheet PI to be found");
        assertNull(associated.getSystemId(), "the PI href must not come back as a live URI: " + associated.getSystemId());
    }

    @Test
    void unconfiguredGetAssociatedStylesheetFetchesExternalDtd() {
        // Leak/discrimination control: the unconfigured engine attempts to fetch the unreachable external DTD and fails. Android's KXmlParser does not fetch
        // external DTDs, so it has nothing to demonstrate here.
        Assumptions.assumeFalse(AttackTestSupport.IS_ANDROID, "Android's KXmlParser does not fetch external DTDs");
        assertThrows(TransformerConfigurationException.class, () -> TransformerFactory.newInstance()
                .getAssociatedStylesheet(AttackTestSupport.resourceSource("associated-stylesheet.xml"), null, null, null));
    }
}
