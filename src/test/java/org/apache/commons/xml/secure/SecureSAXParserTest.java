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

import static org.apache.commons.xml.secure.AttackTestSupport.inputSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.validation.Schema;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.AttributeList;
import org.xml.sax.Attributes;
import org.xml.sax.DTDHandler;
import org.xml.sax.DocumentHandler;
import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.HandlerBase;
import org.xml.sax.InputSource;
import org.xml.sax.Parser;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

@Tag("sax")
class SecureSAXParserTest {

    private static final class ParserSecureReader extends SecureXMLReader implements Parser {

        ParserSecureReader(final XMLReader reader) {
            super(reader);
        }

        @Override
        public void setDocumentHandler(final DocumentHandler handler) {
        }

        @Override
        public void setLocale(final Locale locale) {
        }
    }

    private static final class ReaderSAXParser extends SAXParser {

        private final XMLReader reader;

        ReaderSAXParser(final XMLReader reader) {
            this.reader = reader;
        }

        @Override
        public Parser getParser() {
            return (Parser) reader;
        }

        @Override
        public Object getProperty(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
            return reader.getProperty(name);
        }

        @Override
        public Schema getSchema() {
            return null;
        }

        @Override
        public XMLReader getXMLReader() {
            return reader;
        }

        @Override
        public boolean isNamespaceAware() {
            return false;
        }

        @Override
        public boolean isValidating() {
            return false;
        }

        @Override
        public boolean isXIncludeAware() {
            return false;
        }

        @Override
        public void reset() {
        }

        @Override
        public void setProperty(final String name, final Object value) throws SAXNotRecognizedException, SAXNotSupportedException {
            reader.setProperty(name, value);
        }
    }

    private static final String NAMESPACES = "http://xml.org/sax/features/namespaces";
    private static final String PREFIXES = "http://xml.org/sax/features/namespace-prefixes";
    private static final String DOCUMENT = "<p:root xmlns:p='urn:test'/>";

    private static void assertHandlers(final XMLReader reader, final DefaultHandler expected) {
        assertSame(expected, reader.getDTDHandler());
        assertSame(expected, reader.getEntityResolver());
        assertSame(expected, reader.getErrorHandler());
    }

    private static SAXParser newParserWithSax1Support() {
        assumeFalse(AttackTestSupport.IS_ANDROID, "The secure Expat reader rejects the namespace-prefixes feature required by SAX 1");
        return SecureSAXParserFactory.newNSSAXParser();
    }

    private static void setHandlers(final XMLReader reader, final DefaultHandler handler) {
        reader.setDTDHandler(handler);
        reader.setEntityResolver(handler);
        reader.setErrorHandler(handler);
    }

    @Test
    void cachesSecureViewsAndKeepsThemSecuredAfterReset() throws Exception {
        final SecureSAXParser parser = new SecureSAXParser(SAXParserFactory.newInstance().newSAXParser(), null);
        final XMLReader firstReader = parser.getXMLReader();
        final Parser firstParser = parser.getParser();
        assertSame(firstReader, parser.getXMLReader());
        assertSame(firstParser, parser.getParser());
        parser.setProperty("http://xml.org/sax/properties/lexical-handler", null);
        assertNull(parser.getProperty("http://xml.org/sax/properties/lexical-handler"));
        parser.reset();
        // The views survive the reset rather than being recreated: a caller holding one from before keeps parsing on the floor the reset stripped.
        assertSame(firstReader, parser.getXMLReader());
        assertSame(firstParser, parser.getParser());
        assertInstanceOf(FallbackIgnoreEntityResolver2.class, ((SecureXMLReader) firstReader).getDelegate().getEntityResolver(),
                "the reset must put the floor back on the underlying reader");
    }

    /**
     * Checks that a SAX 1 parse leaves inherited handlers untouched.
     *
     * <p>
     * On the JDK and Apache Xerces, a reader can report a null error handler and still print schema validation errors. Explicitly setting the same null
     * value silences those diagnostics on subsequent SAX 2 parses. Check the setter calls directly so the test does not depend on console output.
     * </p>
     */
    @Test
    void doesNotReinstallUnchangedHandlers() throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "The secure Expat reader rejects the namespace-prefixes feature required by SAX 1");
        final XMLReader reader = new SecureXMLReader(SAXParserFactory.newInstance().newSAXParser().getXMLReader()) {
            @Override
            public void setDTDHandler(final DTDHandler handler) {
                fail("Unexpected DTD handler change");
            }

            @Override
            public void setEntityResolver(final EntityResolver resolver) {
                fail("Unexpected entity resolver change");
            }

            @Override
            public void setErrorHandler(final ErrorHandler handler) {
                fail("Unexpected error handler change");
            }
        };
        new SecureSAXParser(new ReaderSAXParser(reader), null).getParser().parse(inputSource(DOCUMENT));
    }

    @Test
    void exposesSecureParserViewsAndState() throws Exception {
        final SecureSAXParser parser = new SecureSAXParser(SAXParserFactory.newInstance().newSAXParser(), null);
        assertNotNull(parser.getXMLReader());
        assertNotNull(parser.getParser());
        parser.isNamespaceAware();
        parser.isValidating();
        if (AttackTestSupport.SAX_SUPPORTS_SCHEMA) {
            parser.getSchema();
        }
        if (AttackTestSupport.SAX_SUPPORTS_XINCLUDE) {
            parser.isXIncludeAware();
        }
        if (AttackTestSupport.SAX_SUPPORTS_RESET) {
            parser.reset();
        }
    }

    /**
     * A provider can fail while restoring a namespace feature. Preserve the original parse failure, report the cleanup failure
     * as suppressed and still restore the other feature and the content handler.
     */
    @Test
    void preservesParseFailureWhenRestoringNamespacesFails() throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "This test requires a reader that can enable prefixes while processing namespaces");
        final SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        final SAXNotSupportedException restoreFailure = new SAXNotSupportedException("Cannot enable namespaces");
        final XMLReader reader = new SecureXMLReader(factory.newSAXParser().getXMLReader()) {
            @Override
            public void setFeature(final String name, final boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
                if (NAMESPACES.equals(name) && value) {
                    throw restoreFailure;
                }
                super.setFeature(name, value);
            }
        };
        final Parser legacy = new SecureSAXParser(new ReaderSAXParser(reader), null).getParser();
        final SAXException failure = new SAXException("Stop parsing");
        legacy.setDocumentHandler(new HandlerBase() {
            @Override
            public void startDocument() throws SAXException {
                throw failure;
            }
        });
        assertSame(failure, assertThrows(SAXException.class, () -> legacy.parse(inputSource(DOCUMENT))));
        assertEquals(Collections.singletonList(restoreFailure), Arrays.asList(failure.getSuppressed()));
        assertFalse(reader.getFeature(PREFIXES));
        assertNull(reader.getContentHandler());
    }

    /**
     * The SAX 1 adapter requires namespace prefixes. A reader such as Android's Expat can reject that setting before parsing starts.
     * The failed attempt must leave the SAX 2 reader ready for its next document.
     */
    @Test
    void preservesReaderWhenPrefixesAreUnsupported() throws Exception {
        final SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        final XMLReader reader = new SecureSAXParserFactory.SecureExpatXMLReader(factory.newSAXParser().getXMLReader());
        final SAXParser parser = new SecureSAXParser(new ReaderSAXParser(reader), null);
        final DefaultHandler handler = new DefaultHandler();
        reader.setContentHandler(handler);
        assertThrows(SAXNotSupportedException.class, () -> parser.parse(inputSource(DOCUMENT), new HandlerBase()));
        assertSame(handler, reader.getContentHandler());
        assertNull(reader.getEntityResolver());
        assertTrue(reader.getFeature(NAMESPACES));
        assertFalse(reader.getFeature(PREFIXES));
        reader.parse(inputSource(DOCUMENT));
    }

    /**
     * The delegate cannot clear the cached SAX 1 adapter's handlers. A reference kept across reset must stop calling the old
     * document handler and resolver, keep blocking unresolved entities and inherit the reader's new DTD handler, resolver and error handler.
     */
    @Test
    void resetClearsHandlersOnRetainedSax1Parser() throws Exception {
        assumeTrue(AttackTestSupport.SAX_SUPPORTS_RESET);
        final SAXParser parser = newParserWithSax1Support();
        final Parser legacy = parser.getParser();
        final List<String> events = new ArrayList<>();
        final HandlerBase handler = new HandlerBase() {
            @Override
            public InputSource resolveEntity(final String publicId, final String systemId) {
                events.add("resolve");
                return inputSource("allowed");
            }

            @Override
            public void startDocument() {
                events.add("start");
            }
        };
        final String xml = "<!DOCTYPE root [<!ENTITY ext SYSTEM 'urn:unlisted'>]><root>&ext;</root>";
        parser.parse(inputSource(xml), handler);
        assertEquals(Arrays.asList("start", "resolve"), events);
        events.clear();
        parser.reset();
        assertSame(legacy, parser.getParser());
        legacy.parse(inputSource(xml));
        assertTrue(events.isEmpty(), events.toString());
        final XMLReader reader = parser.getXMLReader();
        final DefaultHandler replacement = new DefaultHandler();
        setHandlers(reader, replacement);
        legacy.setDocumentHandler(new HandlerBase() {
            @Override
            public void startDocument() {
                assertHandlers(reader, replacement);
                events.add("replacement");
            }
        });
        legacy.parse(inputSource(xml));
        assertEquals(Collections.singletonList("replacement"), events);
    }

    /**
     * The JAXP HandlerBase overload installs all four SAX 1 handlers. None should displace the SAX 2 registrations, even if the
     * document handler aborts the parse.
     *
     * @param abort whether to throw from the SAX 1 callback.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restoresReaderAfterHandlerBaseParse(final boolean abort) throws Exception {
        final SAXParser parser = newParserWithSax1Support();
        final XMLReader reader = parser.getXMLReader();
        final DefaultHandler handler = new DefaultHandler();
        reader.setContentHandler(handler);
        setHandlers(reader, handler);
        final SAXException failure = new SAXException("Stop parsing");
        final HandlerBase legacy = new HandlerBase() {
            @Override
            public void startDocument() throws SAXException {
                assertSame(this, reader.getDTDHandler());
                assertSame(this, reader.getEntityResolver());
                assertSame(this, reader.getErrorHandler());
                if (abort) {
                    throw failure;
                }
            }
        };
        if (abort) {
            assertSame(failure, assertThrows(SAXException.class, () -> parser.parse(inputSource(DOCUMENT), legacy)));
        } else {
            parser.parse(inputSource(DOCUMENT), legacy);
        }
        assertTrue(parser.isNamespaceAware());
        assertFalse(reader.getFeature(PREFIXES));
        assertSame(handler, reader.getContentHandler());
        assertHandlers(reader, handler);
    }

    /**
     * The SAX 1 adapter enables prefixes, disables namespace processing and replaces the content handler. Without restoration the
     * next SAX 2 parse loses its handler or reports an empty namespace URI and local name. Change the features after obtaining the
     * adapter to verify that each parse preserves the current reader settings.
     *
     * @param namespaces whether to process namespaces.
     * @param prefixes whether to report namespace declarations as attributes.
     */
    @ParameterizedTest
    @CsvSource({"true, false", "true, true", "false, true"})
    void restoresSax2NamespaceSettingsAndContentHandler(final boolean namespaces, final boolean prefixes) throws Exception {
        final SAXParser parser = newParserWithSax1Support();
        final Parser legacy = parser.getParser();
        final XMLReader reader = parser.getXMLReader();
        reader.setFeature(PREFIXES, prefixes);
        reader.setFeature(NAMESPACES, namespaces);
        final List<String> names = new ArrayList<>();
        reader.setContentHandler(new DefaultHandler() {
            @Override
            public void startElement(final String uri, final String localName, final String qName, final Attributes attributes) {
                names.add(uri);
                names.add(localName);
                names.add(qName);
            }
        });
        legacy.setDocumentHandler(new HandlerBase() {
            @Override
            public void startElement(final String name, final AttributeList attributes) {
                names.add(name);
                names.add(attributes.getValue("xmlns:p"));
            }
        });
        legacy.parse(inputSource(DOCUMENT));
        assertEquals(Arrays.asList("p:root", "urn:test"), names);
        assertEquals(namespaces, parser.isNamespaceAware());
        assertEquals(namespaces, reader.getFeature(NAMESPACES));
        assertEquals(prefixes, reader.getFeature(PREFIXES));
        names.clear();
        reader.parse(inputSource(DOCUMENT));
        assertEquals(Arrays.asList(namespaces ? "urn:test" : "", namespaces ? "root" : "", "p:root"), names);
    }

    @Test
    void reusesAReaderThatAlreadyImplementsSax1Parser() throws Exception {
        final ParserSecureReader reader = new ParserSecureReader(SAXParserFactory.newInstance().newSAXParser().getXMLReader());
        final SecureSAXParser parser = new SecureSAXParser(new ReaderSAXParser(reader), null);
        assertSame(reader, parser.getParser());
    }

    /**
     * SAX 1 allows applications to replace handlers during a callback. Until then the adapter uses the reader's registrations.
     * Replacements, including an explicit null, take effect immediately and persist on the SAX 1 view for the next parse by system ID.
     *
     * @param clear whether to clear the handlers instead of installing replacements.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void updatesSax1HandlersDuringParse(final boolean clear) throws Exception {
        final SAXParser parser = newParserWithSax1Support();
        final XMLReader reader = parser.getXMLReader();
        final Parser legacy = parser.getParser();
        final DefaultHandler original = new DefaultHandler();
        final DefaultHandler replacement = clear ? null : new DefaultHandler();
        setHandlers(reader, original);
        legacy.setDocumentHandler(new HandlerBase() {
            @Override
            public void startDocument() {
                assertHandlers(reader, original);
                legacy.setDTDHandler(replacement);
                legacy.setEntityResolver(replacement);
                legacy.setErrorHandler(replacement);
                assertHandlers(reader, replacement);
            }
        });
        legacy.parse(inputSource(DOCUMENT));
        assertHandlers(reader, original);
        legacy.setDocumentHandler(new HandlerBase() {
            @Override
            public void startDocument() {
                assertHandlers(reader, replacement);
            }
        });
        legacy.parse(AttackTestSupport.resourceUrl("referenced.xml").toExternalForm());
        assertHandlers(reader, original);
        assertNull(reader.getContentHandler());
        assertTrue(parser.isNamespaceAware());
        assertFalse(reader.getFeature(PREFIXES));
    }
}
