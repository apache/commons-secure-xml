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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import javax.xml.XMLConstants;
import javax.xml.transform.Result;
import javax.xml.transform.Source;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.stream.StreamResult;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.helpers.AttributesImpl;
import org.xml.sax.helpers.DefaultHandler;

@Tag("schema")
class SecureValidatorTest {

    private static final class PropertyValidator extends Validator {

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
     * Checks that the serializer throws a {@link SAXException} naming the transformer factory when the factory lacks SAX support.
     */
    @Test
    @DisabledInNativeImage
    void rejectsSerializerFactoryWithoutSaxSupport() {
        final TransformerFactory factory = mock(TransformerFactory.class);
        final ValidationSerializer serializer = new ValidationSerializer(factory, new StreamResult(new StringWriter()));
        final SAXException failure = assertThrows(SAXException.class, () -> serializer.startElement("", "root", "root", new AttributesImpl()));
        assertTrue(failure.getMessage().contains(factory.getClass().getName()));
    }

    /**
     * Checks that {@link SAXException#getException()} exposes the original configuration error when the factory cannot create a transformer handler.
     *
     * @throws Exception Thrown if configuring the test factory fails.
     */
    @Test
    @DisabledInNativeImage
    void retainsSerializerConfigurationFailure() throws Exception {
        final SAXTransformerFactory factory = mock(SAXTransformerFactory.class);
        final TransformerConfigurationException failure = new TransformerConfigurationException("handler");
        when(factory.newTransformerHandler()).thenThrow(failure);
        final ValidationSerializer serializer = new ValidationSerializer(factory, new StreamResult(new StringWriter()));
        assertSame(failure, assertThrows(SAXException.class, () -> serializer.startElement("", "root", "root", new AttributesImpl())).getException());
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
}
