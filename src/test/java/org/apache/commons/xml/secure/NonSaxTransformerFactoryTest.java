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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;

import javax.xml.XMLConstants;
import javax.xml.transform.ErrorListener;
import javax.xml.transform.Source;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.URIResolver;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.sax.SAXSource;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests a JAXP provider that accepts SAX input without implementing the optional {@link SAXTransformerFactory} extension.
 */
@Tag("trax")
class NonSaxTransformerFactoryTest {

    /**
     * Exposes the current transformation engine through the standard factory API only.
     *
     * <p>
     * The public class and constructor allow JAXP to select it by name.
     * </p>
     */
    public static class BasicFactory extends TransformerFactory {

        private final TransformerFactory engine = TransformerFactory.newInstance();

        /**
         * The last source passed to the provider for compilation or stylesheet lookup.
         */
        private Source source;

        @Override
        public Source getAssociatedStylesheet(final Source source, final String media, final String title, final String charset) {
            this.source = source;
            // Model a provider that returns a URI without consulting the resolver during the scan.
            return new StreamSource("file:/styles/theme.xsl");
        }

        @Override
        public Object getAttribute(final String name) {
            return engine.getAttribute(name);
        }

        @Override
        public ErrorListener getErrorListener() {
            return engine.getErrorListener();
        }

        @Override
        public boolean getFeature(final String name) {
            return !SAXTransformerFactory.FEATURE.equals(name) && !SAXTransformerFactory.FEATURE_XMLFILTER.equals(name) && engine.getFeature(name);
        }

        @Override
        public URIResolver getURIResolver() {
            return engine.getURIResolver();
        }

        @Override
        public Templates newTemplates(final Source source) throws TransformerConfigurationException {
            this.source = source;
            return engine.newTemplates(source);
        }

        @Override
        public Transformer newTransformer() throws TransformerConfigurationException {
            return engine.newTransformer();
        }

        @Override
        public Transformer newTransformer(final Source source) throws TransformerConfigurationException {
            this.source = source;
            return engine.newTransformer(source);
        }

        @Override
        public void setAttribute(final String name, final Object value) {
            engine.setAttribute(name, value);
        }

        @Override
        public void setErrorListener(final ErrorListener listener) {
            engine.setErrorListener(listener);
        }

        @Override
        public void setFeature(final String name, final boolean value) throws TransformerConfigurationException {
            engine.setFeature(name, value);
        }

        @Override
        public void setURIResolver(final URIResolver resolver) {
            engine.setURIResolver(resolver);
        }
    }

    /**
     * Checks that both compilation paths block {@code document()} by default.
     *
     * <p>
     * The stylesheet always writes a result element. Checking for that element ensures that a failed compilation or an empty output cannot pass
     * the check for a missing resource marker.
     * </p>
     *
     * @param useTemplates Whether to compile reusable templates before creating the transformer.
     * @throws Exception If the stylesheet cannot be compiled or applied.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void blocksDocumentByDefault(final boolean useTemplates) throws Exception {
        final TransformerFactory factory = SecureTransformerFactory.secure(new BasicFactory());
        factory.setErrorListener(AttackTestSupport.STRICT_REPORTER);
        final String body = "<result><xsl:copy-of select=\"document('referenced.xml')\"/></result>";
        final Source stylesheet = AttackTestSupport.streamSource(AttackTestSupport.xsltBody(body));
        stylesheet.setSystemId(AttackTestSupport.resourceUrl("with-document.xsl").toExternalForm());
        final Transformer transformer = useTemplates ? assertInstanceOf(SecureTemplates.class, factory.newTemplates(stylesheet)).newTransformer()
                : factory.newTransformer(stylesheet);
        assertInstanceOf(SecureTransformer.class, transformer);
        transformer.setErrorListener(AttackTestSupport.STRICT_REPORTER);
        final StringWriter output = new StringWriter();
        transformer.transform(AttackTestSupport.streamSource("<root/>"), new StreamResult(output));
        assertTrue(output.toString().contains("<result"));
        assertFalse(output.toString().contains(AttackTestSupport.LEAKED_MARKER));
    }

    /**
     * Checks named provider lookup and identity transformation.
     *
     * <p>
     * A provider can read a {@link SAXSource} without implementing {@link SAXTransformerFactory}. The unconditional cast used to throw
     * {@link ClassCastException} during lookup, before the caller could create a transformer.
     * </p>
     *
     * @throws Exception If the provider cannot create or run the transformer.
     */
    @Test
    void createsBasicFactoryByName() throws Exception {
        final TransformerFactory factory = SecureTransformerFactory.newInstance(BasicFactory.class.getName(), BasicFactory.class.getClassLoader());
        assertFalse(factory instanceof SAXTransformerFactory);
        assertFalse(factory.getFeature(SAXTransformerFactory.FEATURE));
        assertFalse(factory.getFeature(SAXTransformerFactory.FEATURE_XMLFILTER));
        assertTrue(factory.getFeature(SAXSource.FEATURE));
        assertTrue(factory.getFeature(XMLConstants.FEATURE_SECURE_PROCESSING));
        final Transformer transformer = assertInstanceOf(SecureTransformer.class, factory.newTransformer());
        final StringWriter output = new StringWriter();
        transformer.transform(AttackTestSupport.streamSource("<root>identity</root>"), new StreamResult(output));
        assertTrue(output.toString().contains("identity"));
    }

    /**
     * Checks that a basic provider cannot expose the SAX extension through a feature flag.
     *
     * <p>
     * The provider reports a writable feature, but changing the flag cannot give the factory the corresponding handler or filter methods.
     * </p>
     *
     * @param feature The SAX extension feature to query and set.
     */
    @ParameterizedTest
    @ValueSource(strings = {SAXTransformerFactory.FEATURE, SAXTransformerFactory.FEATURE_XMLFILTER})
    void hidesUnsupportedSaxExtensions(final String feature) {
        final TransformerFactory factory = SecureTransformerFactory.secure(new BasicFactory() {

            private boolean enabled = true;

            @Override
            public boolean getFeature(final String name) {
                return feature.equals(name) ? enabled : super.getFeature(name);
            }

            @Override
            public void setFeature(final String name, final boolean value) throws TransformerConfigurationException {
                if (feature.equals(name)) {
                    enabled = value;
                } else {
                    super.setFeature(name, value);
                }
            }
        });
        assertFalse(factory.getFeature(feature));
        assertThrows(TransformerConfigurationException.class, () -> factory.setFeature(feature, true));
        assertThrows(TransformerConfigurationException.class, () -> factory.setFeature(feature, false));
    }

    /**
     * Checks that a provider must still accept secure processing even when it supplies only the standard factory methods.
     */
    @Test
    void rejectsProviderWithoutSecureProcessing() {
        final TransformerFactory provider = new BasicFactory() {
            @Override
            public void setFeature(final String name, final boolean value) throws TransformerConfigurationException {
                assertEquals(XMLConstants.FEATURE_SECURE_PROCESSING, name);
                assertTrue(value);
                throw new TransformerConfigurationException(name);
            }
        };
        assertThrows(SecureException.class, () -> SecureTransformerFactory.secure(provider));
    }

    /**
     * Checks that stylesheet lookup secures the input and consults the caller without letting it replace the provider's resolver.
     *
     * @throws Exception If the document cannot be scanned.
     */
    @Test
    void securesAssociatedStylesheetLookup() throws Exception {
        final BasicFactory provider = new BasicFactory();
        final TransformerFactory factory = SecureTransformerFactory.secure(provider);
        final URIResolver installed = assertInstanceOf(FallbackIgnoreURIResolver.class, provider.getURIResolver());
        final Source blocked = factory.getAssociatedStylesheet(AttackTestSupport.streamSource("<root/>"), null, null, null);
        assertNull(blocked.getSystemId());
        if (TransformerFactories.JAVA_8) {
            assertInstanceOf(DOMSource.class, provider.source);
        } else {
            assertInstanceOf(SecureXMLReader.class, assertInstanceOf(SAXSource.class, provider.source).getXMLReader());
        }
        final URIResolver resolver = (href, base) -> {
            assertEquals("file:/styles/theme.xsl", href);
            return AttackTestSupport.streamSource(AttackTestSupport.xsltBody("<allowed/>"));
        };
        factory.setURIResolver(resolver);
        assertSame(resolver, factory.getURIResolver());
        final Source allowed = factory.getAssociatedStylesheet(AttackTestSupport.streamSource("<root/>"), null, null, null);
        assertInstanceOf(SecureXMLReader.class, assertInstanceOf(SAXSource.class, allowed).getXMLReader());
        factory.setURIResolver(null);
        assertNull(factory.getURIResolver());
        assertSame(installed, provider.getURIResolver());
        assertNull(installed.resolve("theme.xsl", null).getSystemId());
    }

    /**
     * Checks that both compilation paths use a secure reader and preserve the caller's resolver on the resulting transformer.
     *
     * @param useTemplates Whether to compile reusable templates before creating the transformer.
     * @throws Exception If the stylesheet cannot be compiled or applied.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void securesStylesheetAndTransformer(final boolean useTemplates) throws Exception {
        final BasicFactory provider = new BasicFactory();
        final TransformerFactory factory = SecureTransformerFactory.secure(provider);
        final URIResolver resolver = (href, base) -> AttackTestSupport.streamSource("<allowed/>");
        factory.setURIResolver(resolver);
        final Source stylesheet = AttackTestSupport.resourceSource("with-document.xsl");
        final Transformer transformer;
        if (useTemplates) {
            final Templates templates = assertInstanceOf(SecureTemplates.class, factory.newTemplates(stylesheet));
            factory.setURIResolver(null);
            transformer = templates.newTransformer();
        } else {
            transformer = factory.newTransformer(stylesheet);
            factory.setURIResolver(null);
        }
        assertInstanceOf(SecureXMLReader.class, assertInstanceOf(SAXSource.class, provider.source).getXMLReader());
        assertInstanceOf(SecureTransformer.class, transformer);
        assertSame(resolver, transformer.getURIResolver());
        final StringWriter output = new StringWriter();
        transformer.transform(AttackTestSupport.streamSource("<root/>"), new StreamResult(output));
        assertTrue(output.toString().contains("allowed"));
        assertFalse(output.toString().contains(AttackTestSupport.LEAKED_MARKER));
    }
}
