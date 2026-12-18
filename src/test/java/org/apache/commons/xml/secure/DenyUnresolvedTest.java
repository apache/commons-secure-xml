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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.SAXParserFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.transform.TransformerConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.validation.Schema;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.w3c.dom.ls.LSException;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;

/**
 * Tests that the resolver floors reject unresolved references when the {@value SecureException#THROW_ON_UNRESOLVED} system property is set.
 *
 * <p>
 * With the property set, each floor must throw its hook's exception when the caller has no resolver or the resolver declines the reference.
 * The property is read at resolution time, so setting it around a single test cannot leak into the rest of the suite.
 * </p>
 */
class DenyUnresolvedTest {

    private static final String SYSTEM_ID = "http://invalid.example.invalid/external.dtd";

    /**
     * Checks that a declined stylesheet reference fails whether the provider consults the resolver during the scan or leaves the lookup to the wrapper.
     */
    @Test
    @Tag("trax")
    void associatedStylesheetRejectsUnresolvedHref() {
        final TransformerFactory factory = SecureTransformerFactory.newInstance();
        factory.setURIResolver((href, base) -> null);
        assertThrows(TransformerConfigurationException.class,
                () -> factory.getAssociatedStylesheet(AttackTestSupport.resourceSource("associated-stylesheet-plain.xml"), null, null, null));
    }

    /**
     * Checks that a parser with an attached compiled schema still rejects a declined DTD through the caller's configured resolution policy.
     *
     * @throws Exception if schema compilation or parser configuration fails.
     */
    @Test
    @Tag("schema")
    void attachedSchemaRejectsUnresolvedDtd() throws Exception {
        assumeTrue(AttackTestSupport.DOM_SUPPORTS_SCHEMA && AttackTestSupport.SAX_SUPPORTS_SCHEMA);
        final Schema schema = SecureSchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
                .newSchema(AttackTestSupport.streamSource(AttackTestSupport.BENIGN_SCHEMA));
        final String xml = "<!DOCTYPE root SYSTEM 'urn:test:unresolved'><root><child/></root>";
        final DocumentBuilderFactory dom = SecureDocumentBuilderFactory.newNSInstance();
        dom.setSchema(schema);
        final DocumentBuilder builder = AttackTestSupport.strictDocumentBuilder(dom);
        builder.setEntityResolver((publicId, systemId) -> null);
        final SAXException domFailure = assertThrows(SAXException.class, () -> builder.parse(AttackTestSupport.inputSource(xml)));
        assertTrue(domFailure.getMessage().contains(SecureException.THROW_ON_UNRESOLVED));
        final SAXParserFactory sax = SecureSAXParserFactory.newNSInstance();
        sax.setSchema(schema);
        final XMLReader reader = AttackTestSupport.strictXMLReader(sax.newSAXParser().getXMLReader());
        reader.setEntityResolver((publicId, systemId) -> null);
        final SAXException saxFailure = assertThrows(SAXException.class, () -> reader.parse(AttackTestSupport.inputSource(xml)));
        assertTrue(saxFailure.getMessage().contains(SecureException.THROW_ON_UNRESOLVED));
    }

    @AfterEach
    void clearThrowOnUnresolved() {
        System.clearProperty(SecureException.THROW_ON_UNRESOLVED);
    }

    @BeforeEach
    void enableThrowOnUnresolved() {
        System.setProperty(SecureException.THROW_ON_UNRESOLVED, "true");
    }

    @Test
    void floorsThrowOnUnresolved() {
        assertThrows(SAXException.class, () -> new FallbackIgnoreEntityResolver2(null).resolveEntity(null, SYSTEM_ID),
                "EntityResolver2 floor should throw on an unresolved entity");
        assertThrows(XMLStreamException.class, () -> new FallbackIgnoreXMLResolver(null).resolveEntity(null, SYSTEM_ID, null, null),
                "XMLResolver floor should throw on an unresolved entity");
        assertThrows(LSException.class, () -> new FallbackIgnoreLSResourceResolver(null).resolveResource(null, null, null, SYSTEM_ID, null),
                "LSResourceResolver floor should throw on an unresolved resource");
        assertThrows(TransformerException.class, () -> new FallbackIgnoreURIResolver(null, null, () -> false).resolve(SYSTEM_ID, null),
                "URIResolver floor should throw on an unresolved URI");
    }
}
