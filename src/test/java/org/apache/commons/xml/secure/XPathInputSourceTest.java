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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.stream.Stream;

import javax.xml.namespace.QName;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * Tests argument validation and secure parsing for direct and compiled XPath evaluations of an {@link InputSource}.
 * <p>
 * The stock JDK and Apache Xalan implement the {@link InputSource}-taking {@code evaluate} entry points by provisioning an internal document parser that
 * {@code FEATURE_SECURE_PROCESSING} on the {@link XPathFactory} does not reach. The {@link SecureXPathFactory} wrapper parses the input through a secure
 * {@code DocumentBuilder} instead, so the external reference resolves to empty on the floor, while the evaluation itself still works. Tagged {@code xpath}, so
 * it runs under test-stockjdk, test-jdk-xerces, test-xalan and test-xalan-xerces; the Saxon engine takes the separate {@code SaxonProvider} path covered by
 * {@code SaxonXPathExternalCallsTest}.
 * </p>
 */
@Tag("xpath")
class XPathInputSourceTest {

    private static final String EXPRESSION = "string(/root/child)";

    /**
     * {@link AttackTestSupport#xmlBody} content whose single entity reference resolves to {@link AttackTestSupport#LEAKED_MARKER} if the DTD is fetched.
     */
    private static String entityPayload() {
        return "<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE root [\n  <!ENTITY xxe SYSTEM \"" + AttackTestSupport.resourceUrl("referenced.txt") + "\">\n]>\n"
                + AttackTestSupport.xmlBody("&xxe;");
    }

    /**
     * Supplies a missing return type and names that match only the local part or the namespace of a standard return type.
     *
     * @return The invalid return types and their expected exceptions.
     */
    static Stream<Arguments> invalidReturnTypes() {
        return Stream.of(Arguments.of(null, NullPointerException.class),
                Arguments.of(new QName(XPathConstants.STRING.getLocalPart()), IllegalArgumentException.class),
                Arguments.of(new QName(XPathConstants.STRING.getNamespaceURI(), "UNKNOWN"), IllegalArgumentException.class));
    }

    /**
     * Supplies all five JAXP return types and the Java types expected for a nonempty node selection.
     *
     * @return The supported return types and their result classes.
     */
    static Stream<Arguments> supportedReturnTypes() {
        return Stream.of(Arguments.of(XPathConstants.BOOLEAN, Boolean.class), Arguments.of(XPathConstants.NODE, Node.class),
                Arguments.of(XPathConstants.NODESET, NodeList.class), Arguments.of(XPathConstants.NUMBER, Double.class),
                Arguments.of(XPathConstants.STRING, String.class));
    }

    /**
     * Checks that direct and compiled evaluations accept each standard return type even when the caller uses a different prefix.
     *
     * @param type The standard return type.
     * @param expected The expected result class.
     * @throws XPathExpressionException if compilation or evaluation fails.
     */
    @ParameterizedTest(name = "return type = {0}")
    @MethodSource("supportedReturnTypes")
    void acceptsEquivalentReturnTypes(final QName type, final Class<?> expected) throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newInstance().newXPath();
        final QName returnType = new QName(type.getNamespaceURI(), type.getLocalPart(), "other");
        final String path = "/root/child";
        final String xml = AttackTestSupport.xmlBody("42");
        assertInstanceOf(expected, xpath.evaluate(path, AttackTestSupport.inputSource(xml), returnType));
        assertInstanceOf(expected, xpath.compile(path).evaluate(AttackTestSupport.inputSource(xml), returnType));
    }

    /**
     * Checks that direct and compiled evaluations leave the source open and unread when the requested return type is missing or unsupported.
     *
     * @param returnType The invalid return type.
     * @param expected The expected exception class.
     * @throws XPathExpressionException if compilation or the valid evaluation fails.
     */
    @ParameterizedTest(name = "return type = {0}")
    @MethodSource("invalidReturnTypes")
    void rejectsInvalidReturnTypesBeforeParsing(final QName returnType, final Class<? extends Exception> expected) throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newInstance().newXPath();
        final XPathExpression compiled = xpath.compile(EXPRESSION);
        final InputSource source = AttackTestSupport.inputSource(AttackTestSupport.xmlBody("plain text"));
        assertThrows(expected, () -> xpath.evaluate(EXPRESSION, source, returnType));
        assertThrows(expected, () -> compiled.evaluate(source, returnType));
        assertEquals("plain text", compiled.evaluate(source));
    }

    /**
     * Checks that a null expression leaves the caller's source available for a valid evaluation with either overload.
     *
     * @param explicit Whether to request the string return type explicitly.
     * @throws XPathExpressionException if the valid evaluation fails.
     */
    @ParameterizedTest(name = "explicit return type = {0}")
    @ValueSource(booleans = {false, true})
    void rejectsNullExpressionBeforeParsing(final boolean explicit) throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newInstance().newXPath();
        final InputSource source = AttackTestSupport.inputSource(AttackTestSupport.xmlBody("plain text"));
        if (explicit) {
            assertThrows(NullPointerException.class, () -> xpath.evaluate(null, source, XPathConstants.STRING));
        } else {
            assertThrows(NullPointerException.class, () -> xpath.evaluate(null, source));
        }
        assertEquals("plain text", xpath.evaluate(EXPRESSION, source));
    }

    /**
     * Checks that a null source still causes a {@link NullPointerException} even when the return type is also invalid.
     *
     * @throws XPathExpressionException if compilation fails.
     */
    @Test
    void rejectsNullSourceBeforeUnsupportedReturnType() throws XPathExpressionException {
        final XPath xpath = SecureXPathFactory.newInstance().newXPath();
        final XPathExpression compiled = xpath.compile(EXPRESSION);
        final QName unsupported = new QName("UNKNOWN");
        assertThrows(NullPointerException.class, () -> xpath.evaluate(EXPRESSION, (InputSource) null, unsupported));
        assertThrows(NullPointerException.class, () -> compiled.evaluate((InputSource) null, unsupported));
    }

    @Test
    void secureXPathEvaluateDoesNotLeak() throws Exception {
        // Deterministic on every engine: the entity is declared in the internal subset and the floor resolves only its
        // external content — to empty replacement text — so the pre-parse completes and the reference expands to nothing.
        final String result = SecureXPathFactory.newInstance().newXPath().evaluate(EXPRESSION, AttackTestSupport.inputSource(entityPayload()));
        assertFalse(result.contains(AttackTestSupport.LEAKED_MARKER), "external entity leaked into the XPath result: " + result);
    }

    @Test
    void secureXPathEvaluatesPlainDocument() throws Exception {
        // Positive control: the secure pre-parse still evaluates an entity-free document end to end.
        final String result = SecureXPathFactory.newInstance().newXPath().evaluate(EXPRESSION,
                AttackTestSupport.inputSource(AttackTestSupport.xmlBody("plain text")));
        assertEquals("plain text", result, "secured XPath should evaluate a plain document");
    }

    @Test
    void secureXPathExpressionEvaluateDoesNotLeak() throws Exception {
        // Same declared-entity outcome as above on the compiled-expression entry point.
        final String result = SecureXPathFactory.newInstance().newXPath().compile(EXPRESSION).evaluate(AttackTestSupport.inputSource(entityPayload()));
        assertFalse(result.contains(AttackTestSupport.LEAKED_MARKER), "external entity leaked into the compiled XPath result: " + result);
    }

    @Test
    void unconfiguredXPathEvaluateLeaks() throws Exception {
        // Leak control: the unconfigured engine's internal parser resolves the entity, which is exactly what the wrapper exists to prevent.
        final String result = XPathFactory.newInstance().newXPath().evaluate(EXPRESSION, AttackTestSupport.inputSource(entityPayload()));
        assertTrue(result.contains(AttackTestSupport.LEAKED_MARKER), "unconfigured XPath was expected to resolve the external entity, got: " + result);
    }
}
