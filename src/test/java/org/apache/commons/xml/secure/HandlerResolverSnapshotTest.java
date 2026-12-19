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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import javax.xml.transform.Source;
import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.URIResolver;
import javax.xml.transform.sax.SAXResult;
import javax.xml.transform.sax.SAXTransformerFactory;
import javax.xml.transform.sax.TemplatesHandler;
import javax.xml.transform.sax.TransformerHandler;
import javax.xml.transform.stream.StreamSource;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xml.sax.InputSource;
import org.xml.sax.XMLFilter;

/**
 * Tests which URI resolver supplies stylesheets and documents when a factory changes between creating and using SAX handlers.
 */
@Tag("trax")
class HandlerResolverSnapshotTest {

    /**
     * Factory entry points that compile a stylesheet.
     */
    private enum Compiler {
        TEMPLATES, TEMPLATES_HANDLER, TRANSFORMER, TRANSFORMER_HANDLER
    }

    /**
     * Marks the compiled template and the document it reads independently so the output identifies both resolvers.
     *
     * @param name The resolver name, or {@code null} for the unconfigured factory.
     * @return The named resolver, or {@code null}.
     */
    private static URIResolver resolver(final String name) {
        if (name == null) {
            return null;
        }
        return (href, base) -> {
            if (href.endsWith("included.xsl")) {
                final String body = "<xsl:text>stylesheet-" + name + "/</xsl:text><xsl:value-of select=\"document('referenced.xml')/*\"/>";
                final StreamSource stylesheet = AttackTestSupport.streamSource(AttackTestSupport.xsltBody(body));
                stylesheet.setSystemId(AttackTestSupport.resourceUrl("included.xsl").toString());
                return stylesheet;
            }
            return AttackTestSupport.streamSource("<value>document-" + name + "</value>");
        };
    }

    /**
     * Captures the text produced by a direct transformation.
     *
     * @param transformer The transformer to run.
     * @return The result text.
     * @throws TransformerException If transformation fails.
     */
    private static String transform(final Transformer transformer) throws TransformerException {
        final StringBuilder text = new StringBuilder();
        transformer.transform(AttackTestSupport.streamSource("<root/>"), new SAXResult(AttackTestSupport.capturingHandler(text)));
        return text.toString();
    }

    /**
     * Captures the text produced by the handler's own transformation.
     *
     * @param handler The handler to feed.
     * @return The result text.
     * @throws Exception If parsing or transformation fails.
     */
    private static String transform(final TransformerHandler handler) throws Exception {
        final StringBuilder text = new StringBuilder();
        handler.setResult(new SAXResult(AttackTestSupport.capturingHandler(text)));
        SaxSurfaceTestSupport.feed(handler, SaxSurfaceTestSupport.rootInput());
        return text.toString();
    }

    /**
     * Checks that replacing the factory resolver from inside the first include does not redirect the second include or the resulting transformer's
     * {@code document()} call. The replacement must still take effect for the next stylesheet.
     *
     * @param compiler The entry point that starts compilation.
     * @throws Exception If compilation or transformation fails.
     */
    @ParameterizedTest
    @EnumSource(Compiler.class)
    void keepsResolverWhenAnIncludeReconfiguresTheFactory(final Compiler compiler) throws Exception {
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final URIResolver replacement = resolver("B");
        final URIResolver original = resolver("A");
        final URIResolver changing = (href, base) -> {
            if (href.endsWith("first.xsl")) {
                factory.setURIResolver(replacement);
                final StreamSource first = AttackTestSupport.streamSource("<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'/>");
                first.setSystemId("file:/styles/first.xsl");
                return first;
            }
            return original.resolve(href, base);
        };
        factory.setURIResolver(changing);
        final String xml = "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:include href='first.xsl'/><xsl:include href='included.xsl'/></xsl:stylesheet>";
        final StreamSource source = AttackTestSupport.streamSource(xml);
        source.setSystemId("file:/styles/main.xsl");
        final Transformer transformer;
        switch (compiler) {
        case TEMPLATES:
            transformer = factory.newTemplates(source).newTransformer();
            break;
        case TEMPLATES_HANDLER:
            final TemplatesHandler handler = factory.newTemplatesHandler();
            handler.setSystemId(source.getSystemId());
            final InputSource input = AttackTestSupport.inputSource(xml);
            input.setSystemId(source.getSystemId());
            SaxSurfaceTestSupport.feed(handler, input);
            transformer = handler.getTemplates().newTransformer();
            break;
        case TRANSFORMER:
            transformer = factory.newTransformer(source);
            break;
        case TRANSFORMER_HANDLER:
            transformer = factory.newTransformerHandler(source).getTransformer();
            break;
        default:
            throw new AssertionError(compiler);
        }
        assertEquals("stylesheet-A/document-A", transform(transformer));
        assertSame(changing, transformer.getURIResolver());
        assertSame(replacement, factory.getURIResolver());
        assertEquals("document-B", transform(factory.newTransformerHandler(AttackTestSupport.resourceSource("with-document.xsl"))));
    }

    /**
     * Feeds an independent stylesheet scan back into the same factory. The scan must consult the new resolver once, while the outer compilation keeps
     * the original resolver. Both reading the source and resolving an include can call application code.
     *
     * @param fromResolver Whether to start the scan in the resolver instead of the stylesheet source.
     * @throws Exception If compilation or transformation fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nestedAssociatedStylesheetUsesCurrentFactoryResolver(final boolean fromResolver) throws Exception {
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final List<String> lookups = new ArrayList<>();
        final String mapped = "file:/styles/selected.xsl";
        final URIResolver replacement = (href, base) -> {
            lookups.add(href);
            return new StreamSource(mapped);
        };
        final Runnable scan = () -> {
            factory.setURIResolver(replacement);
            final Source document = AttackTestSupport.resourceSource("associated-stylesheet-plain.xml");
            final Source associated = assertDoesNotThrow(() -> factory.getAssociatedStylesheet(document, null, null, null));
            assertEquals(mapped, associated.getSystemId());
        };
        final URIResolver original = resolver("A");
        factory.setURIResolver((href, base) -> {
            if (fromResolver && factory.getURIResolver() != replacement) {
                scan.run();
            }
            return original.resolve(href, base);
        });
        final String xml = "<xsl:stylesheet version='1.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'>"
                + "<xsl:include href='included.xsl'/></xsl:stylesheet>";
        final StreamSource source = new StreamSource(new StringReader(xml)) {
            @Override
            public Reader getReader() {
                if (!fromResolver && factory.getURIResolver() != replacement) {
                    scan.run();
                }
                return super.getReader();
            }
        };
        source.setSystemId("file:/styles/main.xsl");
        assertEquals("stylesheet-A/document-A", transform(factory.newTransformerHandler(source)));
        assertEquals(1, lookups.size(), lookups::toString);
        assertSame(replacement, factory.getURIResolver());
    }

    /**
     * Checks that resetting the handler's transformer restores the resolver captured by the templates, even when it was {@code null}.
     *
     * <p>
     * Call {@link Transformer#transform} directly because Xalan 2.7.3 can lose the handler's SAX input after a transformer reset.
     * </p>
     *
     * @param name The compile-time resolver name, or {@code null} to leave the document unresolved.
     * @throws Exception If compilation or transformation fails.
     */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "A")
    void resetRestoresTemplatesResolver(final String name) throws Exception {
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final URIResolver original = resolver(name);
        factory.setURIResolver(original);
        final Templates templates = factory.newTemplates(AttackTestSupport.resourceSource("with-document.xsl"));
        final URIResolver replacement = resolver("B");
        factory.setURIResolver(replacement);
        final Transformer transformer = factory.newTransformerHandler(templates).getTransformer();
        transformer.setURIResolver(resolver("C"));
        transformer.reset();
        assertSame(original, transformer.getURIResolver());
        assertEquals(name == null ? "" : "document-A", transform(transformer));
        assertSame(replacement, factory.getURIResolver());
    }

    /**
     * Checks that replacing or clearing the factory resolver before the first SAX event leaves the handler's includes and imports unchanged.
     * Transformers, handlers and filters built from the resulting templates must use the same resolver for {@code document()}.
     *
     * @param stylesheet The stylesheet to feed after changing the factory.
     * @param name The initial resolver name, or {@code null} to leave the reference unresolved.
     * @param replacementName The new resolver name, or {@code null} to clear the factory resolver.
     * @throws Exception If compilation or transformation fails.
     */
    @ParameterizedTest
    @CsvSource({"with-include.xsl, A, B", "with-import.xsl, A, B", "with-include.xsl, A,", "with-import.xsl, A,",
            "with-include.xsl, , B", "with-import.xsl, , B"})
    void templatesHandlerKeepsOriginalResolver(final String stylesheet, final String name, final String replacementName) throws Exception {
        final SAXTransformerFactory factory = SaxSurfaceTestSupport.secureFactory();
        final URIResolver original = resolver(name);
        factory.setURIResolver(original);
        final TemplatesHandler handler = factory.newTemplatesHandler();
        final URIResolver replacement = resolver(replacementName);
        factory.setURIResolver(replacement);
        handler.setSystemId(AttackTestSupport.resourceUrl(stylesheet).toString());
        SaxSurfaceTestSupport.feed(handler, SaxSurfaceTestSupport.resourceInput(stylesheet));
        final Templates templates = handler.getTemplates();
        assertNotNull(templates);
        final Transformer transformer = templates.newTransformer();
        final String expected = name == null ? "" : "stylesheet-A/document-A";
        assertEquals(expected, transform(transformer));
        assertSame(original, transformer.getURIResolver());
        assertEquals(expected, transform(factory.newTransformerHandler(templates)));
        final XMLFilter filter = factory.newXMLFilter(templates);
        final StringBuilder text = new StringBuilder();
        filter.setContentHandler(AttackTestSupport.capturingHandler(text));
        filter.parse(SaxSurfaceTestSupport.rootInput());
        assertEquals(expected, text.toString());
        assertSame(replacement, factory.getURIResolver());
    }

    /**
     * Checks that a handler inherits the compiled templates' resolver until the caller explicitly replaces or clears it on the handler's transformer.
     *
     * @param sameFactory Whether to reuse the factory that compiled the templates.
     * @param name The compile-time resolver name, or {@code null} to leave the document unresolved.
     * @throws Exception If compilation or transformation fails.
     */
    @ParameterizedTest
    @CsvSource({"true, A", "false, A", "true,", "false,"})
    void transformerHandlerKeepsTemplatesResolver(final boolean sameFactory, final String name) throws Exception {
        final SAXTransformerFactory compiler = SaxSurfaceTestSupport.secureFactory();
        final URIResolver original = resolver(name);
        compiler.setURIResolver(original);
        final Templates templates = compiler.newTemplates(AttackTestSupport.resourceSource("with-document.xsl"));
        final SAXTransformerFactory factory = sameFactory ? compiler : SaxSurfaceTestSupport.secureFactory();
        factory.setURIResolver(resolver("B"));
        final TransformerHandler handler = factory.newTransformerHandler(templates);
        assertEquals(name == null ? "" : "document-A", transform(handler));
        assertSame(original, handler.getTransformer().getURIResolver());

        final TransformerHandler overridden = factory.newTransformerHandler(templates);
        overridden.getTransformer().setURIResolver(resolver("C"));
        assertEquals("document-C", transform(overridden));

        final TransformerHandler cleared = factory.newTransformerHandler(templates);
        cleared.getTransformer().setURIResolver(null);
        assertEquals("", transform(cleared));
    }
}
