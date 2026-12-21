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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import javax.xml.XMLConstants;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.Result;
import javax.xml.transform.Source;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.SAXResult;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.sax.TemplatesHandler;
import javax.xml.transform.sax.TransformerHandler;
import javax.xml.transform.stream.StreamResult;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.ProcessingInstruction;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLFilter;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.Locator2Impl;
import org.xml.sax.helpers.AttributesImpl;
import org.xml.sax.helpers.DefaultHandler;

@Tag("schema")
class SecureValidatorTest {

    /**
     * Requires secure processing before returning the supplied identity handler or reporting a configuration failure.
     */
    private static final class TestHandlerFactory extends SAXTransformerFactory {

        /**
         * The exact exception the serializer must preserve.
         */
        private final TransformerConfigurationException failure = new TransformerConfigurationException("handler");

        private TransformerHandler handler;

        /**
         * Tracks whether the serializer enabled secure processing before requesting the handler.
         */
        private boolean secureProcessing;

        @Override
        public Source getAssociatedStylesheet(final Source source, final String media, final String title, final String charset) {
            return fail("Unexpected call to getAssociatedStylesheet(Source, String, String, String)");
        }

        @Override
        public Object getAttribute(final String name) {
            return fail("Unexpected call to getAttribute(String)");
        }

        @Override
        public ErrorListener getErrorListener() {
            return fail("Unexpected call to getErrorListener()");
        }

        @Override
        public boolean getFeature(final String name) {
            return fail("Unexpected call to getFeature(String)");
        }

        @Override
        public URIResolver getURIResolver() {
            return fail("Unexpected call to getURIResolver()");
        }

        @Override
        public Templates newTemplates(final Source source) {
            return fail("Unexpected call to newTemplates(Source)");
        }

        @Override
        public TemplatesHandler newTemplatesHandler() {
            return fail("Unexpected call to newTemplatesHandler()");
        }

        @Override
        public Transformer newTransformer() {
            return fail("Unexpected call to newTransformer()");
        }

        @Override
        public Transformer newTransformer(final Source source) {
            return fail("Unexpected call to newTransformer(Source)");
        }

        @Override
        public TransformerHandler newTransformerHandler() throws TransformerConfigurationException {
            assertTrue(secureProcessing, "Secure processing must be enabled before creating the transformer handler");
            if (handler == null) {
                throw failure;
            }
            return handler;
        }

        @Override
        public TransformerHandler newTransformerHandler(final Source source) {
            return fail("Unexpected call to newTransformerHandler(Source)");
        }

        @Override
        public TransformerHandler newTransformerHandler(final Templates templates) {
            return fail("Unexpected call to newTransformerHandler(Templates)");
        }

        @Override
        public XMLFilter newXMLFilter(final Source source) {
            return fail("Unexpected call to newXMLFilter(Source)");
        }

        @Override
        public XMLFilter newXMLFilter(final Templates templates) {
            return fail("Unexpected call to newXMLFilter(Templates)");
        }

        @Override
        public void setAttribute(final String name, final Object value) {
            fail("Unexpected call to setAttribute(String, Object)");
        }

        @Override
        public void setErrorListener(final ErrorListener listener) {
            fail("Unexpected call to setErrorListener(ErrorListener)");
        }

        @Override
        public void setFeature(final String name, final boolean value) {
            assertEquals(XMLConstants.FEATURE_SECURE_PROCESSING, name);
            secureProcessing = value;
        }

        @Override
        public void setURIResolver(final URIResolver resolver) {
            fail("Unexpected call to setURIResolver(URIResolver)");
        }
    }

    /**
     * Represents a provider without SAX support. The serializer must reject it before calling any factory method.
     */
    private static final class NonSaxTransformerFactory extends TransformerFactory {

        @Override
        public Source getAssociatedStylesheet(final Source source, final String media, final String title, final String charset) {
            return fail("Unexpected call to getAssociatedStylesheet(Source, String, String, String)");
        }

        @Override
        public Object getAttribute(final String name) {
            return fail("Unexpected call to getAttribute(String)");
        }

        @Override
        public ErrorListener getErrorListener() {
            return fail("Unexpected call to getErrorListener()");
        }

        @Override
        public boolean getFeature(final String name) {
            return fail("Unexpected call to getFeature(String)");
        }

        @Override
        public URIResolver getURIResolver() {
            return fail("Unexpected call to getURIResolver()");
        }

        @Override
        public Templates newTemplates(final Source source) {
            return fail("Unexpected call to newTemplates(Source)");
        }

        @Override
        public Transformer newTransformer() {
            return fail("Unexpected call to newTransformer()");
        }

        @Override
        public Transformer newTransformer(final Source source) {
            return fail("Unexpected call to newTransformer(Source)");
        }

        @Override
        public void setAttribute(final String name, final Object value) {
            fail("Unexpected call to setAttribute(String, Object)");
        }

        @Override
        public void setErrorListener(final ErrorListener listener) {
            fail("Unexpected call to setErrorListener(ErrorListener)");
        }

        @Override
        public void setFeature(final String name, final boolean value) {
            fail("Unexpected call to setFeature(String, boolean)");
        }

        @Override
        public void setURIResolver(final URIResolver resolver) {
            fail("Unexpected call to setURIResolver(URIResolver)");
        }
    }

    private static class PropertyValidator extends Validator {

        private final Validator delegate;

        PropertyValidator() throws SAXException {
            delegate = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema().newValidator();
        }

        @Override
        public ErrorHandler getErrorHandler() {
            return delegate.getErrorHandler();
        }

        @Override
        public boolean getFeature(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
            return delegate.getFeature(name);
        }

        @Override
        public Object getProperty(final String name) {
            return "value";
        }

        @Override
        public LSResourceResolver getResourceResolver() {
            return delegate.getResourceResolver();
        }

        @Override
        public void reset() {
            delegate.reset();
        }

        @Override
        public void setErrorHandler(final ErrorHandler errorHandler) {
            delegate.setErrorHandler(errorHandler);
        }

        @Override
        public void setFeature(final String name, final boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
            delegate.setFeature(name, value);
        }

        @Override
        public void setProperty(final String name, final Object object) {
            // This test double only needs to supply a property value.
        }

        @Override
        public void setResourceResolver(final LSResourceResolver resourceResolver) {
            delegate.setResourceResolver(resourceResolver);
        }

        @Override
        public void validate(final Source source, final Result result)
                throws SAXException, IOException {
            delegate.validate(source, result);
        }
    }

    /**
     * A serializer that writes the final element but leaves flushing the supplied writer to its owner.
     */
    private static final class UnflushedHandler extends DefaultHandler2 implements TransformerHandler {

        private final Transformer transformer;
        private Writer writer;

        UnflushedHandler() throws TransformerConfigurationException {
            transformer = TransformerFactory.newInstance().newTransformer();
        }

        @Override
        public void endDocument() throws SAXException {
            try {
                writer.write("<root/>");
            } catch (final IOException e) {
                throw new SAXException(e);
            }
        }

        @Override
        public String getSystemId() {
            return fail("Unexpected call to getSystemId()");
        }

        @Override
        public Transformer getTransformer() {
            return transformer;
        }

        @Override
        public void setResult(final Result result) {
            writer = ((StreamResult) result).getWriter();
        }

        @Override
        public void setSystemId(final String systemId) {
            fail("Unexpected call to setSystemId(String)");
        }
    }

    /**
     * Supplies sources that the validator passes through without creating an XML reader.
     *
     * @return A DOM, an empty SAX source and a SAX source with its own reader.
     */
    private static Stream<Source> unmodifiedSources() {
        return Stream.of(new DOMSource(), new SAXSource(), new SAXSource(SecureSAXParserFactory.newNSXMLReader(), new InputSource()));
    }

    /**
     * Checks that the XML 1.1 serializer flushes its own UTF-8 encoder when the handler leaves the writer unflushed.
     * The caller has only the byte stream and cannot flush bytes buffered in the encoder.
     *
     * @param failOnFlush whether the destination throws an exception when flushed.
     * @throws Exception Thrown if the serializer cannot process the SAX events.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void flushesXml11ByteOutput(final boolean failOnFlush) throws Exception {
        final TestHandlerFactory factory = new TestHandlerFactory();
        factory.handler = new UnflushedHandler();
        final IOException failure = new IOException("flush");
        final ByteArrayOutputStream output = new ByteArrayOutputStream() {
            @Override
            public void close() {
                fail("Serializer closed the caller's byte stream");
            }

            @Override
            public void flush() throws IOException {
                if (failOnFlush) {
                    throw failure;
                }
            }
        };
        final ValidationSerializer serializer = new ValidationSerializer(factory, new StreamResult(output));
        final Locator2Impl locator = new Locator2Impl();
        locator.setXMLVersion("1.1");
        serializer.setDocumentLocator(locator);
        serializer.startDocument();
        serializer.startElement("", "root", "root", new AttributesImpl());
        serializer.endElement("", "root", "root");
        if (failOnFlush) {
            assertSame(failure, assertThrows(SAXException.class, serializer::endDocument).getException());
        } else {
            serializer.endDocument();
            assertEquals("<root/>", new String(output.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void getsPropertiesFromTheDelegate() throws Exception {
        assertEquals("value", new SecureValidator(new PropertyValidator(), false).getProperty("property"));
    }

    /**
     * Checks that a plain output file name yields a stream the validator can close.
     *
     * <p>
     * A missing input system ID and a non-file input URI both leave the destination under the validator's control. Handing the file name directly to
     * the serializer could leave a stream open after validation.
     * </p>
     *
     * @param inputSystemId the non-file input URI, or {@code null} for an input without a system ID.
     * @param directory     the temporary directory for the output file.
     * @throws IOException Thrown if the file cannot be created, opened or closed.
     */
    @ParameterizedTest(name = "input system ID = {0}")
    @NullSource
    @ValueSource(strings = "urn:example:input")
    void ownsTheStreamForAPlainFileName(final String inputSystemId, @TempDir final Path directory) throws IOException {
        final String outputSystemId = Files.createFile(directory.resolve("output.xml")).toString();
        try (OutputStream stream = SecureValidator.openFile(new InputSource(inputSystemId), outputSystemId)) {
            assertNotNull(stream);
        }
    }

    @Test
    void preservesNonRemovableResolverFloorAndForwardsConfiguration() throws Exception {
        final SecureValidator validator = new SecureValidator(SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema().newValidator(), false);
        final DefaultHandler errorHandler = new DefaultHandler();
        final LSResourceResolver resolver = (type, namespace, publicId, systemId, base) -> null;
        validator.setErrorHandler(errorHandler);
        assertSame(errorHandler, validator.getErrorHandler());
        assertNull(validator.getResourceResolver());
        validator.setResourceResolver(resolver);
        validator.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        validator.setProperty(TestConstants.LOCALE_PROPERTY, Locale.ROOT);
        assertEquals(Locale.ROOT, validator.getProperty(TestConstants.LOCALE_PROPERTY));
        assertSame(resolver, validator.getResourceResolver());
        assertTrue(validator.getFeature(XMLConstants.FEATURE_SECURE_PROCESSING));
        assertThrows(SAXNotRecognizedException.class, () -> validator.getProperty(TestConstants.ACCESS_EXTERNAL_SCHEMA));
        validator.reset();
        assertNull(validator.getResourceResolver());
    }

    /**
     * Checks that a processing instruction without data survives serialization.
     *
     * <p>
     * SAX allows a provider to report {@code null} for missing data. Supply the event directly because Xerces normally supplies an empty string.
     * Reparse the output to verify that the serializer kept the instruction and its target.
     * </p>
     *
     * @param version the XML version reported by the SAX provider.
     * @throws Exception Thrown if serialization or reparsing fails.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1.0", "1.1"})
    void preservesProcessingInstructionWithoutData(final String version) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID, "Android has no JDK serializer for US-ASCII output");
        final Locator2Impl locator = new Locator2Impl();
        locator.setXMLVersion(version);
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (OutputStreamWriter writer = new OutputStreamWriter(output, StandardCharsets.US_ASCII)) {
            final ValidationSerializer serializer = new ValidationSerializer(TransformerFactory.newInstance(), new StreamResult(writer));
            serializer.setDocumentLocator(locator);
            serializer.startDocument();
            serializer.processingInstruction("format", null);
            serializer.startElement("", "root", "root", new AttributesImpl());
            serializer.endElement("", "root", "root");
            serializer.endDocument();
        }
        final ByteArrayInputStream input = new ByteArrayInputStream(output.toByteArray());
        final ProcessingInstruction instruction = assertInstanceOf(ProcessingInstruction.class,
                SecureDocumentBuilderFactory.newNSDocumentBuilder().parse(input).getFirstChild());
        assertEquals("format", instruction.getTarget());
        assertEquals("", instruction.getData());
    }

    /**
     * Checks that the serializer detects a carriage return even when the reader does not report the XML version.
     *
     * <p>
     * Supply the SAX event directly so the check also runs with readers such as Android's Expat that normalize the data before reporting it.
     * </p>
     */
    @Test
    void rejectsCarriageReturnInProcessingInstructionWithoutLocator() {
        final ValidationSerializer serializer = new ValidationSerializer(TransformerFactory.newInstance(), new StreamResult(new ByteArrayOutputStream()));
        serializer.startDocument();
        final SAXException failure = assertThrows(SAXException.class, () -> serializer.processingInstruction("test", "one\r"));
        assertTrue(failure.getMessage().contains("0xd"), failure.getMessage());
    }

    /**
     * Checks that the serializer throws a {@link SAXException} naming the transformer factory when the factory lacks SAX support.
     */
    @Test
    void rejectsSerializerFactoryWithoutSaxSupport() {
        final TransformerFactory factory = new NonSaxTransformerFactory();
        final ValidationSerializer serializer = new ValidationSerializer(factory, new StreamResult(new StringWriter()));
        final SAXException failure = assertThrows(SAXException.class, () -> serializer.startElement("", "root", "root", new AttributesImpl()));
        assertTrue(failure.getMessage().contains(NonSaxTransformerFactory.class.getName()), failure.getMessage());
    }

    /**
     * Checks local names when a SAX provider reports an empty qualified name. The handler accepts every event, so only the serializer's
     * encoding check can reject the name.
     *
     * @param element the element's local name.
     * @param attribute the attribute's local name.
     * @throws Exception Thrown if handler creation or writer cleanup fails.
     */
    @ParameterizedTest
    @CsvSource({"caf\u00e9,id", "root,caf\u00e9"})
    void rejectsUnencodableLocalNames(final String element, final String attribute) throws Exception {
        final TestHandlerFactory factory = new TestHandlerFactory();
        factory.handler = new UnflushedHandler();
        final AttributesImpl attributes = new AttributesImpl();
        attributes.addAttribute("", attribute, "", "CDATA", "value");
        try (OutputStreamWriter writer = new OutputStreamWriter(new ByteArrayOutputStream(), StandardCharsets.US_ASCII)) {
            final ValidationSerializer serializer = new ValidationSerializer(factory, new StreamResult(writer));
            serializer.startDocument();
            assertThrows(SAXException.class, () -> serializer.startElement("", element, "", attributes));
        }
    }

    /**
     * Checks that handler creation starts with secure processing enabled and that {@link SAXException#getException()} preserves the original failure.
     */
    @Test
    void retainsSerializerConfigurationFailure() {
        final TestHandlerFactory factory = new TestHandlerFactory();
        final ValidationSerializer serializer = new ValidationSerializer(factory, new StreamResult(new StringWriter()));
        final SAXException failure = assertThrows(SAXException.class, () -> serializer.startElement("", "root", "root", new AttributesImpl()));
        assertSame(factory.failure, failure.getException());
    }

    /**
     * Checks that the serializer writes the root element even when the SAX event producer omits the optional document locator.
     *
     * @throws Exception Thrown if the serializer cannot process the SAX events.
     */
    @Test
    void serializesEventsWithoutADocumentLocator() throws Exception {
        final StringWriter writer = new StringWriter();
        final ValidationSerializer serializer = new ValidationSerializer(TransformerFactory.newInstance(), new StreamResult(writer));
        serializer.startDocument();
        serializer.startElement("", "root", "root", new AttributesImpl());
        serializer.endElement("", "root", "root");
        serializer.endDocument();
        assertTrue(writer.toString().contains("<root"));
    }

    /**
     * Checks that passing a source directly to the validator leaves the source intact and avoids a parser feature query.
     * Providers such as Apache Xerces throw an exception on every query for the unsupported feature.
     *
     * @param source The source to pass through unchanged.
     * @throws Exception If the validator cannot be created or validation fails.
     */
    @ParameterizedTest
    @MethodSource("unmodifiedSources")
    void skipsParserSelectionForUnmodifiedSources(final Source source) throws Exception {
        final List<Source> received = new ArrayList<>();
        final Validator delegate = new PropertyValidator() {
            @Override
            public boolean getFeature(final String name) {
                return fail("Unexpected feature query for " + name);
            }

            @Override
            public void validate(final Source actual, final Result result) {
                received.add(actual);
            }
        };
        new SecureValidator(delegate, false).validate(source);
        assertEquals(1, received.size());
        assertSame(source, received.get(0));
    }

    /**
     * Checks that a validator that cannot report its parser selection uses the schema's setting for validation. The wrapper must still expose
     * the provider's exception to callers that request the feature explicitly.
     *
     * @param recognized Whether the validator recognizes the feature but cannot report its value.
     * @param pluggable Whether the schema selected provider discovery.
     * @throws Exception If the reader cannot be created or validation fails.
     */
    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void usesSchemaParserSelectionWhenFeatureIsUnavailable(final boolean recognized, final boolean pluggable) throws Exception {
        assumeFalse(AttackTestSupport.IS_ANDROID && !pluggable, "Android has no JDK serializer");
        final String feature = SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER;
        final List<String> queries = new ArrayList<>();
        final Validator delegate = new PropertyValidator() {
            @Override
            public boolean getFeature(final String name) throws SAXNotRecognizedException, SAXNotSupportedException {
                queries.add(name);
                if (recognized) {
                    throw new SAXNotSupportedException(name);
                }
                throw new SAXNotRecognizedException(name);
            }

            @Override
            public void validate(final Source source, final Result result) {
                final SecureXMLReader reader = assertInstanceOf(SecureXMLReader.class, assertInstanceOf(SAXSource.class, source).getXMLReader());
                final SecureXMLReader expected = (SecureXMLReader) SecureSAXParserFactory.newXMLReader(pluggable);
                assertEquals(expected.getDelegate().getClass(), reader.getDelegate().getClass());
                assertInstanceOf(SAXResult.class, result);
            }
        };
        final Validator validator = new SecureValidator(delegate, pluggable);
        validator.validate(AttackTestSupport.streamSource("<root/>"), new StreamResult(new StringWriter()));
        assertEquals(Collections.singletonList(feature), queries);
        final Class<? extends SAXException> expected = recognized ? SAXNotSupportedException.class : SAXNotRecognizedException.class;
        assertThrows(expected, () -> validator.getFeature(feature));
    }
}
