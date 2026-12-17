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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.stream.Stream;

import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathEvaluationResult;
import javax.xml.xpath.XPathEvaluationResult.XPathResultType;
import javax.xml.xpath.XPathException;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import javax.xml.xpath.XPathNodes;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Tests the Java 9 {@code evaluateExpression} methods through the public JAXP interfaces. The library itself compiles against Java 8.
 * <p>
 * The JDK provider implements typed conversions that the interface defaults and Apache Xalan lack. Use the JDK provider to exercise those conversions
 * and the configured provider to check secure parsing across the provider matrix.
 * </p>
 */
@Tag("xpath")
class SecureXPathEvaluationTest {

    private static final String XML = "<root><item>first</item><item>second</item></root>";
    private static final String ITEMS = "/root/item";
    private static final String COUNT = "count(/root/item)";

    /**
     * Checks both the inferred XPath type and the numeric value of the count.
     *
     * @param result The provider's evaluation result.
     */
    private static void assertCount(final XPathEvaluationResult<?> result) {
        assertEquals(XPathResultType.NUMBER, result.type());
        assertEquals(2.0, result.value());
    }

    /**
     * Checks that the provider exposes the selected nodes in document order through the Java 9 collection API.
     *
     * @param nodes The selected items.
     * @throws XPathException if an item cannot be accessed.
     */
    private static void assertItems(final XPathNodes nodes) throws XPathException {
        assertEquals(2, nodes.size());
        assertEquals("first", nodes.get(0).getTextContent());
        assertEquals("second", nodes.get(1).getTextContent());
    }

    /**
     * Checks that the inferred node set retains the selected parser's DOM, the root namespace and only the text surrounding the external entity.
     *
     * @param documentType The DOM implementation produced by the selected parser.
     * @param result The result of selecting the document element.
     * @throws XPathException if the root node cannot be accessed.
     */
    private static void assertSecureRoot(final Class<? extends Document> documentType, final XPathEvaluationResult<?> result) throws XPathException {
        assertEquals(XPathResultType.NODESET, result.type());
        final Node root = assertInstanceOf(XPathNodes.class, result.value()).get(0);
        assertEquals(documentType, root.getOwnerDocument().getClass());
        assertEquals("urn:test", root.getNamespaceURI());
        assertEquals("beforeafter", root.getTextContent());
    }

    /**
     * Builds a namespaced document whose surrounding text must survive suppression of the external entity.
     *
     * @return A new source for each evaluation.
     */
    private static InputSource entitySource() {
        return inputSource("<!DOCTYPE root [<!ENTITY xxe SYSTEM \"" + AttackTestSupport.resourceUrl("referenced.txt") + "\">]>"
                + "<root xmlns='urn:test'>before&xxe;after</root>");
    }

    /**
     * Supplies the JDK's errors for an impossible conversion, an unsupported class and a missing class.
     *
     * @return Requested result classes and expected exceptions.
     */
    static Stream<Arguments> invalidResultTypes() {
        return Stream.of(Arguments.of(Node.class, XPathExpressionException.class), Arguments.of(Float.class, IllegalArgumentException.class),
                Arguments.of(null, NullPointerException.class));
    }

    /**
     * Supplies the JDK's scalar conversions of the same XPath count.
     *
     * @return Requested result classes and expected values.
     */
    static Stream<Arguments> scalarResults() {
        return Stream.of(Arguments.of(Integer.class, 2), Arguments.of(Long.class, 2L), Arguments.of(Double.class, 2.0),
                Arguments.of(Boolean.class, true), Arguments.of(String.class, "2"));
    }

    /**
     * Checks that typed evaluation never gives the provider's internal parser an opportunity to resolve an external entity.
     *
     * @throws XPathExpressionException if evaluation fails.
     */
    @Test
    void blocksExternalEntities() throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newInstance().newXPath();
        final String expression = "string(/*)";
        assertEquals("beforeafter", xpath.evaluateExpression(expression, entitySource(), String.class));
        assertEquals("beforeafter", xpath.compile(expression).evaluateExpression(entitySource(), String.class));
    }

    /**
     * Checks that a context-free expression accepts a null context object while a null input source is rejected.
     *
     * @throws XPathExpressionException if evaluation fails.
     */
    @Test
    void distinguishesNullContextFromNullSource() throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newDefaultInstance().newXPath();
        final XPathExpression compiled = xpath.compile("1 + 1");
        assertEquals(2, xpath.evaluateExpression("1 + 1", (Object) null, Integer.class));
        assertEquals(2, compiled.evaluateExpression((Object) null, Integer.class));
        assertThrows(NullPointerException.class, () -> xpath.evaluateExpression("1 + 1", (InputSource) null, Integer.class));
        assertThrows(NullPointerException.class, () -> compiled.evaluateExpression((InputSource) null, Integer.class));
    }

    /**
     * Checks that the overloads without a result class reach the same provider conversion as an explicit {@link XPathEvaluationResult} request.
     *
     * @throws XPathExpressionException if parsing or evaluation fails.
     */
    @Test
    void evaluatesInferredResults() throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newDefaultInstance().newXPath();
        final XPathExpression compiled = xpath.compile(COUNT);
        final Document document = SecureXPath.parse(inputSource(XML), false);
        assertCount(xpath.evaluateExpression(COUNT, document));
        assertCount(xpath.evaluateExpression(COUNT, inputSource(XML)));
        assertCount(compiled.evaluateExpression(document));
        assertCount(compiled.evaluateExpression(inputSource(XML)));
        assertCount(xpath.evaluateExpression(COUNT, document, XPathEvaluationResult.class));
        assertCount(xpath.evaluateExpression(COUNT, inputSource(XML), XPathEvaluationResult.class));
        assertCount(compiled.evaluateExpression(document, XPathEvaluationResult.class));
        assertCount(compiled.evaluateExpression(inputSource(XML), XPathEvaluationResult.class));
    }

    /**
     * Checks that a node set is exposed as {@link XPathNodes} and a single node retains its identity in the caller's DOM.
     *
     * @throws XPathException if parsing, evaluation or node access fails.
     */
    @Test
    void evaluatesNodes() throws XPathException {
        final XPath xpath = SecureXPathFactory.newDefaultInstance().newXPath();
        final XPathExpression compiled = xpath.compile(ITEMS);
        final Document document = SecureXPath.parse(inputSource(XML), false);
        assertItems(xpath.evaluateExpression(ITEMS, document, XPathNodes.class));
        assertItems(xpath.evaluateExpression(ITEMS, inputSource(XML), XPathNodes.class));
        assertItems(compiled.evaluateExpression(document, XPathNodes.class));
        assertItems(compiled.evaluateExpression(inputSource(XML), XPathNodes.class));
        final Node first = document.getDocumentElement().getFirstChild();
        assertSame(first, xpath.evaluateExpression(ITEMS, document, Node.class));
        assertSame(first, compiled.evaluateExpression(document, Node.class));
        assertEquals("first", xpath.evaluateExpression(ITEMS, inputSource(XML), Node.class).getTextContent());
        assertEquals("first", compiled.evaluateExpression(inputSource(XML), Node.class).getTextContent());
    }

    /**
     * Checks direct and compiled conversions for both context objects and input sources. The interface defaults always produce a Double for numbers.
     *
     * @param type The requested result class.
     * @param expected The expected value, including its Java type.
     * @throws XPathExpressionException if parsing or evaluation fails.
     */
    @ParameterizedTest(name = "result type = {0}")
    @MethodSource("scalarResults")
    void evaluatesScalarResults(final Class<?> type, final Object expected) throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newDefaultInstance().newXPath();
        final XPathExpression compiled = xpath.compile(COUNT);
        final Document document = SecureXPath.parse(inputSource(XML), false);
        assertEquals(expected, xpath.evaluateExpression(COUNT, document, type));
        assertEquals(expected, xpath.evaluateExpression(COUNT, inputSource(XML), type));
        assertEquals(expected, compiled.evaluateExpression(document, type));
        assertEquals(expected, compiled.evaluateExpression(inputSource(XML), type));
    }

    /**
     * Checks that direct and compiled evaluations keep the parser choice captured when the XPath was created, even if the factory changes afterward.
     * With Apache Xerces on the class path, the two settings produce distinct DOM implementations.
     *
     * @param overrideDefaultParser Whether the XPath should use the pluggable parser.
     * @throws Exception if configuring the factory, parsing or evaluation fails.
     */
    @ParameterizedTest(name = "jdk.xml.overrideDefaultParser = {0}")
    @ValueSource(booleans = {false, true})
    void parsesNamespacedSourcesSecurely(final boolean overrideDefaultParser) throws Exception {
        final XPathFactory factory = SecureXPathFactory.newDefaultInstance();
        factory.setFeature(SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER, overrideDefaultParser);
        final XPath xpath = factory.newXPath();
        factory.setFeature(SecureSAXParserFactory.OVERRIDE_DEFAULT_PARSER, !overrideDefaultParser);
        final Document expected = SecureDocumentBuilderFactory.newNSInstance(overrideDefaultParser).newDocumentBuilder().parse(inputSource(XML));
        assertSecureRoot(expected.getClass(), xpath.evaluateExpression("/*", entitySource()));
        assertSecureRoot(expected.getClass(), xpath.compile("/*").evaluateExpression(entitySource()));
    }

    /**
     * Checks that a malformed document retains the secure parser's failure as the cause of the XPath exception.
     *
     * @throws XPathExpressionException if compilation fails.
     */
    @Test
    void preservesParseFailures() throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newInstance().newXPath();
        final XPathExpression compiled = xpath.compile(COUNT);
        assertInstanceOf(SAXException.class, assertThrows(XPathExpressionException.class,
                () -> xpath.evaluateExpression(COUNT, inputSource("<root>"), Double.class)).getCause());
        assertInstanceOf(SAXException.class, assertThrows(XPathExpressionException.class,
                () -> compiled.evaluateExpression(inputSource("<root>"), Double.class)).getCause());
    }

    /**
     * Checks that rejecting a null XPath expression leaves the source available for a valid evaluation.
     *
     * @param inferred Whether to use the overload that infers the result type.
     * @throws XPathExpressionException if the valid evaluation fails.
     */
    @ParameterizedTest(name = "inferred result type = {0}")
    @ValueSource(booleans = {false, true})
    void rejectsNullExpressionBeforeParsing(final boolean inferred) throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newInstance().newXPath();
        final InputSource source = inputSource(XML);
        if (inferred) {
            assertThrows(NullPointerException.class, () -> xpath.evaluateExpression(null, source));
        } else {
            assertThrows(NullPointerException.class, () -> xpath.evaluateExpression(null, source, String.class));
        }
        assertEquals("2", xpath.evaluateExpression(COUNT, source, String.class));
    }

    /**
     * Checks that a missing result class is rejected before the parser can read or close the caller's source.
     *
     * @param compiled Whether to compile the expression before evaluation.
     * @throws XPathExpressionException if compilation or the valid evaluation fails.
     */
    @ParameterizedTest(name = "compiled = {0}")
    @ValueSource(booleans = {false, true})
    void rejectsNullResultTypeBeforeParsing(final boolean compiled) throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newInstance().newXPath();
        final InputSource source = inputSource(XML);
        if (compiled) {
            final XPathExpression expression = xpath.compile(COUNT);
            assertThrows(NullPointerException.class, () -> expression.evaluateExpression(source, null));
            assertEquals("2", expression.evaluateExpression(source, String.class));
        } else {
            assertThrows(NullPointerException.class, () -> xpath.evaluateExpression(COUNT, source, null));
            assertEquals("2", xpath.evaluateExpression(COUNT, source, String.class));
        }
    }

    /**
     * Checks that checked conversion failures and unchecked argument errors retain their expected exception types.
     *
     * @param type The requested result class.
     * @param expected The exception the provider throws for this request.
     * @throws XPathExpressionException if parsing or compilation fails.
     */
    @ParameterizedTest(name = "result type = {0}, expected exception = {1}")
    @MethodSource("invalidResultTypes")
    void reportsInvalidResultTypes(final Class<?> type, final Class<? extends Exception> expected) throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newDefaultInstance().newXPath();
        final XPathExpression compiled = xpath.compile(COUNT);
        final Document document = SecureXPath.parse(inputSource(XML), false);
        assertThrows(expected, () -> xpath.evaluateExpression(COUNT, document, type));
        assertThrows(expected, () -> xpath.evaluateExpression(COUNT, inputSource(XML), type));
        assertThrows(expected, () -> compiled.evaluateExpression(document, type));
        assertThrows(expected, () -> compiled.evaluateExpression(inputSource(XML), type));
    }
}
