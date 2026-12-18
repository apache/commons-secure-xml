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
import static org.apache.commons.xml.secure.AttackTestSupport.streamSource;
import static org.apache.commons.xml.secure.AttackTestSupport.strictDocumentBuilder;
import static org.apache.commons.xml.secure.AttackTestSupport.strictXMLReader;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URL;
import java.net.URLClassLoader;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.transform.Source;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.Attributes;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.Attributes2Impl;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Tests XSD validation through the DOM and SAX factories' {@code setSchema} methods.
 *
 * <p>
 * Both the JDK and Apache Xerces use a generic validator for an unfamiliar schema. That path can still add default attributes, so checking defaults
 * alone misses the loss of ID information, normalized values and declarations of unparsed entities.
 * </p>
 */
@Tag("schema")
class SchemaAttachmentTest {

    /**
     * Copies the attributes while they are valid, including which ones the schema supplied.
     */
    private static final class RootHandler extends DefaultHandler {

        private Attributes2Impl attributes;

        @Override
        public void startElement(final String uri, final String localName, final String qName, final Attributes attrs) {
            attributes = new Attributes2Impl(attrs);
        }
    }

    private static final String XSD = "<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema'>"
            + "<xs:element name='root'><xs:complexType>"
            + "<xs:attribute name='id' type='xs:ID' use='required'/>"
            + "<xs:attribute name='label' type='xs:token'/>"
            + "<xs:attribute name='quantity' type='xs:integer' default='25'/>"
            + "<xs:attribute name='image' type='xs:ENTITY'/>"
            + "</xs:complexType></xs:element></xs:schema>";

    private static final String USE_GRAMMAR_POOL_ONLY = "http://apache.org/xml/features/internal/validation/schema/use-grammar-pool-only";

    private static final String ROOT = "<root id='record' label='   A    B   '/>";

    /**
     * The entity is declared in the internal subset. Validating its name requires the declaration and never reads the image.
     */
    private static final String DOCTYPE = "<!DOCTYPE root [<!NOTATION png SYSTEM 'image/png'><!ENTITY logo SYSTEM 'logo.png' NDATA png>]>";

    /**
     * Compiles one or two grammars. Xerces uses different schema implementations for the two cases.
     *
     * @param multiple whether to include a second target namespace.
     * @return the secured schema.
     * @throws Exception if compilation fails.
     */
    private static Schema compile(final boolean multiple) throws Exception {
        final SchemaFactory factory = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        if (!multiple) {
            return factory.newSchema(streamSource(XSD));
        }
        final StreamSource other = streamSource("<xs:schema xmlns:xs='http://www.w3.org/2001/XMLSchema' targetNamespace='urn:other'>"
                + "<xs:element name='item' type='xs:string'/></xs:schema>");
        other.setSystemId("urn:other-schema");
        return factory.newSchema(new Source[] {streamSource(XSD), other});
    }

    /**
     * Checks the underlying provider directly so a failure in the secure wrapper cannot cause a test to skip.
     * Some OpenJDK 8 factories always compile fixed grammars from sources and do not expose this setting.
     *
     * @return whether the provider allows additional grammars during validation.
     * @throws SAXException if the provider cannot enable secure processing.
     */
    private static boolean supportsAdditionalGrammars() throws SAXException {
        final SchemaFactory factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        try {
            factory.setFeature(USE_GRAMMAR_POOL_ONLY, false);
            return true;
        } catch (final SAXNotRecognizedException | SAXNotSupportedException e) {
            return false;
        }
    }

    /**
     * Skips platforms such as Android whose bundled parsers do not implement schema attachment.
     */
    @BeforeEach
    void requireSchemaSupport() {
        assumeTrue(AttackTestSupport.DOM_SUPPORTS_SCHEMA && AttackTestSupport.SAX_SUPPORTS_SCHEMA);
    }

    /**
     * Checks DOM ID lookup and attribute type information alongside whitespace normalization and schema defaults.
     *
     * @param multiple whether to compile multiple grammars.
     * @throws Exception if schema compilation or parsing fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesDomSchemaInformation(final boolean multiple) throws Exception {
        final DocumentBuilderFactory factory = SecureDocumentBuilderFactory.newNSInstance();
        factory.setSchema(compile(multiple));
        final Document document = strictDocumentBuilder(factory).parse(inputSource(ROOT));
        final Element root = document.getDocumentElement();
        assertSame(root, document.getElementById("record"));
        final Attr id = root.getAttributeNode("id");
        assertTrue(id.isId());
        assertTrue(id.getSpecified());
        assertEquals("ID", id.getSchemaTypeInfo().getTypeName());
        assertEquals(XMLConstants.W3C_XML_SCHEMA_NS_URI, id.getSchemaTypeInfo().getTypeNamespace());
        assertEquals("A B", root.getAttribute("label"));
        final Attr quantity = root.getAttributeNode("quantity");
        assertEquals("25", quantity.getValue());
        assertFalse(quantity.getSpecified());
        assertEquals("integer", quantity.getSchemaTypeInfo().getTypeName());
    }

    /**
     * Checks that SAX reports the normalized token and distinguishes explicit attributes from schema defaults.
     *
     * @param multiple whether to compile multiple grammars.
     * @throws Exception if schema compilation or parsing fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesSaxSchemaInformation(final boolean multiple) throws Exception {
        final SAXParserFactory factory = SecureSAXParserFactory.newNSInstance();
        factory.setSchema(compile(multiple));
        final XMLReader reader = strictXMLReader(factory.newSAXParser().getXMLReader());
        final RootHandler handler = new RootHandler();
        reader.setContentHandler(handler);
        reader.parse(inputSource(ROOT));
        assertEquals("A B", handler.attributes.getValue("label"));
        assertEquals("record", handler.attributes.getValue("id"));
        assertTrue(handler.attributes.isSpecified("id"));
        assertEquals("25", handler.attributes.getValue("quantity"));
        assertFalse(handler.attributes.isSpecified("quantity"));
    }

    /**
     * Checks that both parsers accept the declared {@code xs:ENTITY} just as the standalone validator does.
     * A generic validator can miss the DTD declaration and report that {@code logo} is undeclared.
     *
     * @throws Exception if schema compilation, validation or parsing fails.
     */
    @Test
    void acceptsDeclaredUnparsedEntity() throws Exception {
        final Schema schema = compile(false);
        final String xml = DOCTYPE + "<root id='record' image='logo'/>";
        schema.newValidator().validate(streamSource(xml));
        final DocumentBuilderFactory dom = SecureDocumentBuilderFactory.newNSInstance();
        dom.setSchema(schema);
        assertEquals("logo", strictDocumentBuilder(dom).parse(inputSource(xml)).getDocumentElement().getAttribute("image"));
        final SAXParserFactory sax = SecureSAXParserFactory.newNSInstance();
        sax.setSchema(schema);
        final XMLReader reader = strictXMLReader(sax.newSAXParser().getXMLReader());
        final RootHandler handler = new RootHandler();
        reader.setContentHandler(handler);
        reader.parse(inputSource(xml));
        assertEquals("logo", handler.attributes.getValue("image"));
    }

    /**
     * Checks that both parsers still report validation errors for undeclared entities, missing required attributes and invalid typed values.
     *
     * @param xml the invalid instance.
     * @throws Exception if schema compilation or parser configuration fails.
     */
    @ParameterizedTest
    @ValueSource(strings = {DOCTYPE + "<root id='record' image='missing'/>", "<root/>", "<root id='bad id'/>", "<root id='record' quantity='bad'/>"})
    void rejectsInvalidInstances(final String xml) throws Exception {
        final Schema schema = compile(false);
        final DocumentBuilderFactory dom = SecureDocumentBuilderFactory.newNSInstance();
        dom.setSchema(schema);
        final DocumentBuilder builder = strictDocumentBuilder(dom);
        assertThrows(SAXParseException.class, () -> builder.parse(inputSource(xml)));
        final SAXParserFactory sax = SecureSAXParserFactory.newNSInstance();
        sax.setSchema(schema);
        final XMLReader reader = strictXMLReader(sax.newSAXParser().getXMLReader());
        assertThrows(SAXParseException.class, () -> reader.parse(inputSource(xml)));
    }

    /**
     * Checks that each factory and its products expose the original schema. Replacing or clearing it on a factory must leave existing parsers alone,
     * including after reset. A caller-supplied schema must still pass through unchanged.
     *
     * @throws Exception if schema compilation or parser creation fails.
     */
    @Test
    void preservesSchemaIdentityAcrossReplacementAndReset() throws Exception {
        final DocumentBuilderFactory dom = SecureDocumentBuilderFactory.newNSInstance();
        final SAXParserFactory sax = SecureSAXParserFactory.newNSInstance();
        final Schema original = compile(false);
        dom.setSchema(original);
        sax.setSchema(original);
        assertSame(original, dom.getSchema());
        assertSame(original, sax.getSchema());
        final DocumentBuilder builder = dom.newDocumentBuilder();
        final SAXParser parser = sax.newSAXParser();
        assertSame(original, builder.getSchema());
        assertSame(original, parser.getSchema());
        assertInstanceOf(SecureValidator.class, builder.getSchema().newValidator());
        assertInstanceOf(SecureValidatorHandler.class, parser.getSchema().newValidatorHandler());

        final Schema replacement = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI).newSchema(streamSource(XSD));
        dom.setSchema(replacement);
        sax.setSchema(replacement);
        assertSame(replacement, dom.getSchema());
        assertSame(replacement, sax.getSchema());
        assertSame(replacement, dom.newDocumentBuilder().getSchema());
        assertSame(replacement, sax.newSAXParser().getSchema());

        dom.setSchema(original);
        sax.setSchema(original);
        dom.setSchema(null);
        sax.setSchema(null);
        assertNull(dom.getSchema());
        assertNull(sax.getSchema());
        assertNull(dom.newDocumentBuilder().getSchema());
        assertNull(sax.newSAXParser().getSchema());
        builder.reset();
        parser.reset();
        assertSame(original, builder.getSchema());
        assertSame(original, parser.getSchema());
        assertTrue(builder.parse(inputSource(ROOT)).getDocumentElement().getAttributeNode("id").isId());
        final XMLReader reader = strictXMLReader(parser.getXMLReader());
        assertThrows(SAXParseException.class, () -> reader.parse(inputSource("<root/>")));
    }

    /**
     * Checks that a parser using native validation still consults the caller's resolver and ignores a declined DTD. Reset must discard the resolver
     * and keep validation active. A DTD-supplied attribute makes successful resolution observable without reading an external file.
     *
     * @param resolve whether the caller supplies the DTD.
     * @throws Exception if schema compilation or parsing fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keepsEntityResolutionRestricted(final boolean resolve) throws Exception {
        final String xml = "<!DOCTYPE root SYSTEM 'urn:test:attributes'><root id='record'/>";
        final EntityResolver resolver = (publicId, systemId) -> {
            assertEquals("urn:test:attributes", systemId);
            return resolve ? inputSource("<!ATTLIST root label CDATA '  from   DTD  '>") : null;
        };
        final Schema schema = compile(false);
        final DocumentBuilderFactory dom = SecureDocumentBuilderFactory.newNSInstance();
        dom.setSchema(schema);
        final DocumentBuilder builder = strictDocumentBuilder(dom);
        builder.setEntityResolver(resolver);
        assertEquals(resolve ? "from DTD" : "", builder.parse(inputSource(xml)).getDocumentElement().getAttribute("label"));
        builder.reset();
        builder.setErrorHandler(AttackTestSupport.STRICT_REPORTER);
        final Element root = builder.parse(inputSource(xml)).getDocumentElement();
        assertFalse(root.hasAttribute("label"));
        assertTrue(root.getAttributeNode("id").isId());

        final SAXParserFactory sax = SecureSAXParserFactory.newNSInstance();
        sax.setSchema(schema);
        final SAXParser parser = sax.newSAXParser();
        final XMLReader reader = strictXMLReader(parser.getXMLReader());
        reader.setEntityResolver(resolver);
        final RootHandler handler = new RootHandler();
        reader.setContentHandler(handler);
        reader.parse(inputSource(xml));
        assertEquals(resolve ? "from DTD" : null, handler.attributes.getValue("label"));
        parser.reset();
        final RootHandler afterReset = new RootHandler();
        strictXMLReader(reader).setContentHandler(afterReset);
        reader.parse(inputSource(xml));
        assertNull(afterReset.attributes.getValue("label"));
        assertEquals("25", afterReset.attributes.getValue("quantity"));
    }

    /**
     * Checks that a fixed schema cannot acquire a missing declaration from the instance's schema location hint. The referenced local schema would
     * accept the document, but the attached schema has no declaration for its root. Even an empty source array creates a fixed schema.
     *
     * @param empty whether to compile zero grammars or one grammar for a different namespace.
     * @throws Exception if schema compilation or parser configuration fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ignoresInstanceHintsWithFixedSchema(final boolean empty) throws Exception {
        final SchemaFactory factory = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        final Schema schema = empty ? factory.newSchema(new Source[0]) : factory.newSchema(AttackTestSupport.resourceUrl("included.xsd"));
        // When supported, changing the factory after compilation must leave the schema's grammar pool fixed.
        if (supportsAdditionalGrammars()) {
            factory.setFeature(USE_GRAMMAR_POOL_ONLY, false);
        }
        assertNotSame(schema, ParserSchema.forParser(schema, DocumentBuilderFactory.newInstance().getClass()));
        assertNotSame(schema, ParserSchema.forParser(schema, SAXParserFactory.newInstance().getClass()));
        final String instance = AttackTestSupport.resourceUrl("schema-location-instance.xml").toString();
        final EntityResolver unexpected = (publicId, systemId) -> {
            throw new AssertionError("Unexpected schema lookup: " + systemId);
        };
        final DocumentBuilderFactory dom = SecureDocumentBuilderFactory.newNSInstance();
        dom.setSchema(schema);
        final DocumentBuilder builder = strictDocumentBuilder(dom);
        builder.setEntityResolver(unexpected);
        assertThrows(SAXParseException.class, () -> builder.parse(new InputSource(instance)));
        final SAXParserFactory sax = SecureSAXParserFactory.newNSInstance();
        sax.setSchema(schema);
        final XMLReader reader = strictXMLReader(sax.newSAXParser().getXMLReader());
        reader.setEntityResolver(unexpected);
        assertThrows(SAXParseException.class, () -> reader.parse(new InputSource(instance)));
    }

    /**
     * Checks that instance-supplied schema locations remain blocked. The local fixture would otherwise supply a valid declaration for the root.
     * Both the no-argument factory method and Xerces' extensible grammar pool can load schemas during parsing.
     *
     * @param extensible whether to allow additional grammars when compiling an empty set of schemas.
     * @throws Exception if parser configuration or schema compilation fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keepsDynamicSchemasWrapped(final boolean extensible) throws Exception {
        final SchemaFactory factory = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        final Schema schema;
        if (extensible) {
            assumeTrue(supportsAdditionalGrammars(), "The schema factory cannot enable additional grammars");
            factory.setFeature(USE_GRAMMAR_POOL_ONLY, false);
            schema = factory.newSchema(new Source[0]);
            factory.setFeature(USE_GRAMMAR_POOL_ONLY, true);
        } else {
            schema = factory.newSchema();
        }
        assertSame(schema, ParserSchema.forParser(schema, DocumentBuilderFactory.newInstance().getClass()));
        assertSame(schema, ParserSchema.forParser(schema, SAXParserFactory.newInstance().getClass()));
        final String instance = AttackTestSupport.resourceUrl("schema-location-instance.xml").toString();
        final DocumentBuilderFactory dom = SecureDocumentBuilderFactory.newNSInstance();
        dom.setSchema(schema);
        final DocumentBuilder builder = strictDocumentBuilder(dom);
        assertThrows(SAXException.class, () -> builder.parse(new InputSource(instance)));
        final SAXParserFactory sax = SecureSAXParserFactory.newNSInstance();
        sax.setSchema(schema);
        final XMLReader reader = strictXMLReader(sax.newSAXParser().getXMLReader());
        assertThrows(SAXException.class, () -> reader.parse(new InputSource(instance)));
    }

    /**
     * Checks that a compiled schema stays wrapped for an unknown parser provider.
     *
     * @throws Exception if compilation fails.
     */
    @Test
    void keepsSchemaWrappedForUnknownFactories() throws Exception {
        final Schema schema = compile(false);
        assertSame(schema, ParserSchema.forParser(schema, DocumentBuilderFactory.class));
        assertSame(schema, ParserSchema.forParser(schema, SAXParserFactory.class));
    }

    /**
     * Checks the fallback in both directions when Apache Xerces and the platform's Xerces use different grammar pool interfaces.
     * A mismatched parser must validate through the secured handler.
     *
     * @param platformSchema whether the JDK compiles the schema and Apache Xerces parses the instance.
     * @throws Exception if schema compilation or parsing fails.
     */
    @ParameterizedTest
    @DisabledInNativeImage
    @ValueSource(booleans = {false, true})
    void keepsSchemaWrappedAcrossProviders(final boolean platformSchema) throws Exception {
        assumeTrue(DocumentBuilderFactory.newInstance().getClass().getName().startsWith("org.apache.xerces."));
        final Schema schema = platformSchema ? SecureSchemaFactory.newDefaultInstance().newSchema(streamSource(XSD)) : compile(false);
        final Class<?> domProvider = platformSchema ? DocumentBuilderFactory.newInstance().getClass() :
                Class.forName(SecureDocumentBuilderFactory.JDK_DOCUMENT_BUILDER_FACTORY);
        final Class<?> saxProvider = platformSchema ? SAXParserFactory.newInstance().getClass() :
                Class.forName(SecureSAXParserFactory.JDK_SAX_PARSER_FACTORY);
        assertSame(schema, ParserSchema.forParser(schema, domProvider));
        assertSame(schema, ParserSchema.forParser(schema, saxProvider));
        final DocumentBuilderFactory dom = platformSchema ? SecureDocumentBuilderFactory.newNSInstance() : SecureDocumentBuilderFactory.newDefaultNSInstance();
        final SAXParserFactory sax = platformSchema ? SecureSAXParserFactory.newNSInstance() : SecureSAXParserFactory.newDefaultNSInstance();
        dom.setSchema(schema);
        sax.setSchema(schema);
        final DocumentBuilder builder = strictDocumentBuilder(dom);
        final SAXParser parser = sax.newSAXParser();
        assertSame(schema, builder.getSchema());
        assertSame(schema, parser.getSchema());
        assertEquals("25", builder.parse(inputSource(ROOT)).getDocumentElement().getAttribute("quantity"));
        final XMLReader reader = strictXMLReader(parser.getXMLReader());
        reader.parse(inputSource(ROOT));
        assertThrows(SAXParseException.class, () -> builder.parse(inputSource("<root/>")));
        assertThrows(SAXParseException.class, () -> reader.parse(inputSource("<root/>")));
    }

    /**
     * Checks that two copies of Apache Xerces cannot exchange native schemas. Their grammar pool interfaces have identical names but different
     * defining class loaders, so the second copy requires the secured handler.
     *
     * @throws Exception if compilation or class loading fails.
     */
    @Test
    @DisabledInNativeImage
    void keepsSchemaWrappedAcrossClassLoaders() throws Exception {
        final Class<?> dom = DocumentBuilderFactory.newInstance().getClass();
        assumeTrue(dom.getName().startsWith("org.apache.xerces."));
        final Class<?> sax = SAXParserFactory.newInstance().getClass();
        final Schema schema = compile(false);
        final URL xerces = dom.getProtectionDomain().getCodeSource().getLocation();
        try (URLClassLoader isolated = new URLClassLoader(new URL[] {xerces}, null)) {
            for (final Class<?> provider : new Class<?>[] {dom, sax}) {
                final Class<?> other = isolated.loadClass(provider.getName());
                assertNotSame(provider, other);
                assertNotSame(schema, ParserSchema.forParser(schema, provider));
                assertSame(schema, ParserSchema.forParser(schema, other));
            }
        }
    }
}
