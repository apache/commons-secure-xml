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

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.namespace.QName;
import javax.xml.parsers.FactoryConfigurationError;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFunctionResolver;
import javax.xml.xpath.XPathVariableResolver;

import org.w3c.dom.Document;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * {@link XPath} wrapper that parses each {@link InputSource} with a secure, namespace-aware {@link javax.xml.parsers.DocumentBuilder} and passes the
 * resulting {@link Document} to the delegate.
 *
 * <p>
 * The JDK and Apache Xalan use an internal parser for {@link XPath#evaluate(String, InputSource, QName)} that the
 * {@link XMLConstants#FEATURE_SECURE_PROCESSING} setting on the {@link javax.xml.xpath.XPathFactory} does not control. Passing the source directly to
 * the delegate would bypass the library's secure parser, which resolves external references to empty content. The {@link SecureXPathExpression} returned
 * by {@link #compile(String)} also calls {@link #parse(InputSource, boolean)}, which creates a new document builder for each parse.
 * </p>
 *
 * <p>
 * Java evaluates {@code parse(...)} before invoking {@code delegate.evaluate(...)}. By the time the delegate receives the {@link Document}, the parser
 * has already read and may have closed the caller's stream. Both wrappers therefore check for null arguments and unsupported {@link QName} return types
 * before parsing. Otherwise, a parse failure could mask the required {@link NullPointerException} or {@link IllegalArgumentException} with an
 * {@link XPathExpressionException}. The provider still checks XPath syntax, evaluates the expression and converts the result.
 * </p>
 *
 * <p>
 * Both wrappers also check for null arguments before parsing in the Java 9 {@code evaluateExpression} overloads. The interface defaults map the requested
 * class to a {@link QName} and cast the result of {@code evaluate}. For example, requesting an {@link Integer} leads to a cast of a {@link Double} to
 * {@link Integer}. Overriding the generic methods preserves the provider's typed conversions. The overloads without a result class call these methods
 * with {@code XPathEvaluationResult.class}. To compile against Java 8, the overrides omit {@code @Override} and call the provider through a method handle.
 * </p>
 */
final class SecureXPath implements XPath {

    /**
     * The provider's Java 9 typed evaluation method, or {@code null} on earlier runtimes.
     */
    private static final MethodHandle MH_evaluateExpression =
            MethodHandleFactory.findVirtual(XPath.class, "evaluateExpression", Object.class, String.class, Object.class, Class.class);

    /**
     * The return types defined by JAXP for the {@code evaluate} overloads that take a {@link QName}.
     */
    private static final List<QName> RETURN_TYPES =
            Arrays.asList(XPathConstants.BOOLEAN, XPathConstants.NODE, XPathConstants.NODESET, XPathConstants.NUMBER, XPathConstants.STRING);

    /**
     * Checks the arguments common to direct and compiled evaluations before parsing can consume the source or mask an argument error.
     *
     * @param source The document to evaluate against.
     * @param returnType The requested return type.
     * @throws NullPointerException if either argument is null.
     * @throws IllegalArgumentException if the return type is unsupported.
     */
    static void checkArguments(final InputSource source, final QName returnType) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(returnType, "returnType");
        if (!RETURN_TYPES.contains(returnType)) {
            throw new IllegalArgumentException("Unsupported XPath return type " + returnType);
        }
    }

    /**
     * Invokes a typed evaluation on an XPath or a compiled expression. XPath providers can reject an unsupported result type with an
     * {@link IllegalArgumentException}, which {@link MethodHandleFactory#invokeExact} would wrap in an {@link IllegalStateException}.
     *
     * @param <T> The result type.
     * @param type The requested result class.
     * @param evaluation The provider call.
     * @return The provider's result.
     * @throws XPathExpressionException if evaluation fails.
     */
    static <T> T invokeEvaluation(final Class<T> type, final MethodHandleFactory.ThrowableCallable<Object> evaluation) throws XPathExpressionException {
        try {
            return type.cast(evaluation.call());
        } catch (final XPathExpressionException | RuntimeException | Error e) {
            throw e;
        } catch (final Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Parses the source through a secure, namespace-aware {@link javax.xml.parsers.DocumentBuilder}, mirroring the namespace awareness of the parser the
     * engine would have provisioned.
     *
     * @param source           The document to evaluate against.
     * @param overrideDefaultParser Whether the document build should use the pluggable parser lookup instead of the platform's built-in parser.
     * @return The parsed document.
     * @throws NullPointerException     Thrown if {@code source} is {@code null}, per the {@link XPath} contract.
     * @throws XPathExpressionException Thrown if the source cannot be parsed.
     * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
     *                                   configuration error} or if the implementation is not available or cannot be instantiated.
     * @throws SecureException Thrown if a (non-Android) factory cannot support the secure processing feature {@link XMLConstants#FEATURE_SECURE_PROCESSING}.
     */
    static Document parse(final InputSource source, final boolean overrideDefaultParser) throws XPathExpressionException {
        Objects.requireNonNull(source, "source");
        try {
            return SecureDocumentBuilderFactory.newNSInstance(overrideDefaultParser).newDocumentBuilder().parse(source);
        } catch (final ParserConfigurationException | SAXException | IOException e) {
            throw new XPathExpressionException(e);
        }
    }

    private final XPath delegate;

    /**
     * Snapshot of the factory's {@code jdk.xml.overrideDefaultParser} outcome at creation, just as the JDK copies the feature onto the XPath objects it
     * creates.
     */
    final boolean overrideDefaultParser;

    /**
     * Constructs a new instance.
     *
     * @param delegate              The delegate to wrap; must not be {@code null}.
     * @param overrideDefaultParser whether the {@link InputSource} document builds should use the pluggable parser lookup instead of the platform's built-in
     *                              parser.
     * @throws NullPointerException Thrown if {@code delegate} is {@code null}.
     */
    SecureXPath(final XPath delegate, final boolean overrideDefaultParser) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.overrideDefaultParser = overrideDefaultParser;
    }

    @Override
    public XPathExpression compile(final String expression) throws XPathExpressionException {
        final XPathExpression compiled = delegate.compile(expression);
        return compiled == null ? null : new SecureXPathExpression(compiled, overrideDefaultParser);
    }

    /**
     * {@inheritDoc}
     *
     * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
     *                                   configuration error} or if the implementation is not available or cannot be instantiated.
     */
    @Override
    public String evaluate(final String expression, final InputSource source) throws XPathExpressionException {
        Objects.requireNonNull(expression, "expression");
        return delegate.evaluate(expression, parse(source, overrideDefaultParser));
    }

    /**
     * {@inheritDoc}
     *
     * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
     *                                   configuration error} or if the implementation is not available or cannot be instantiated.
     */
    @Override
    public Object evaluate(final String expression, final InputSource source, final QName returnType) throws XPathExpressionException {
        Objects.requireNonNull(expression, "expression");
        checkArguments(source, returnType);
        return delegate.evaluate(expression, parse(source, overrideDefaultParser), returnType);
    }

    @Override
    public String evaluate(final String expression, final Object item) throws XPathExpressionException {
        return delegate.evaluate(expression, item);
    }

    @Override
    public Object evaluate(final String expression, final Object item, final QName returnType) throws XPathExpressionException {
        return delegate.evaluate(expression, item, returnType);
    }

    /**
     * Evaluates an expression against a securely parsed document using the provider's Java 9 result conversion.
     *
     * @param <T> The result type.
     * @param expression The XPath expression.
     * @param source The document to parse.
     * @param type The requested result class.
     * @return The typed result.
     * @throws NullPointerException if any argument is null. The source is left unread.
     * @throws XPathExpressionException if parsing or evaluation fails.
     * @since 1.1.2
     */
    public <T> T evaluateExpression(final String expression, final InputSource source, final Class<T> type) throws XPathExpressionException {
        Objects.requireNonNull(expression, "expression");
        Objects.requireNonNull(type, "type");
        return evaluateExpression(expression, parse(source, overrideDefaultParser), type);
    }

    /**
     * Delegates the Java 9 typed evaluation for an existing context item.
     *
     * @param <T> The result type.
     * @param expression The XPath expression.
     * @param item The context item.
     * @param type The requested result class.
     * @return The typed result.
     * @throws XPathExpressionException if evaluation fails.
     * @since 1.1.2
     */
    public <T> T evaluateExpression(final String expression, final Object item, final Class<T> type) throws XPathExpressionException {
        if (MH_evaluateExpression == null) {
            throw new UnsupportedOperationException("XPath.evaluateExpression requires Java 9 or later");
        }
        return invokeEvaluation(type, () -> MH_evaluateExpression.invokeExact(delegate, expression, item, type));
    }

    @Override
    public NamespaceContext getNamespaceContext() {
        return delegate.getNamespaceContext();
    }

    @Override
    public XPathFunctionResolver getXPathFunctionResolver() {
        return delegate.getXPathFunctionResolver();
    }

    @Override
    public XPathVariableResolver getXPathVariableResolver() {
        return delegate.getXPathVariableResolver();
    }

    @Override
    public void reset() {
        delegate.reset();
    }

    @Override
    public void setNamespaceContext(final NamespaceContext nsContext) {
        delegate.setNamespaceContext(nsContext);
    }

    @Override
    public void setXPathFunctionResolver(final XPathFunctionResolver resolver) {
        delegate.setXPathFunctionResolver(resolver);
    }

    @Override
    public void setXPathVariableResolver(final XPathVariableResolver resolver) {
        delegate.setXPathVariableResolver(resolver);
    }
}
