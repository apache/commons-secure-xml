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

import java.lang.invoke.MethodHandle;
import java.util.Objects;

import javax.xml.namespace.QName;
import javax.xml.parsers.FactoryConfigurationError;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathExpressionException;

import org.xml.sax.InputSource;

/**
 * {@link XPathExpression} wrapper that applies the same {@link InputSource} rewrite as {@link SecureXPath} to the compiled evaluation entry points.
 * <p>
 * Both {@code evaluate} and {@code evaluateExpression} build the document through a secure, namespace-aware parser. The compiled delegate receives the
 * parsed document, so {@link #evaluate(InputSource, QName)} uses {@link SecureXPath#checkArguments(InputSource, QName)} to reject an invalid return type
 * before the parser reads the source.
 * </p>
 *
 * <p>
 * As in {@link SecureXPath}, the generic methods override the Java 9 defaults at run time and preserve the provider's result conversions. They omit
 * {@code @Override} to compile on Java 8.
 * </p>
 */
final class SecureXPathExpression implements XPathExpression {

    /**
     * The provider's Java 9 typed evaluation method, or {@code null} on earlier runtimes.
     */
    private static final MethodHandle MH_evaluateExpression =
            MethodHandleFactory.findVirtual(XPathExpression.class, "evaluateExpression", Object.class, Object.class, Class.class);

    private final XPathExpression delegate;

    /**
     * Snapshot of the factory's {@code jdk.xml.overrideDefaultParser} outcome, inherited from the {@link SecureXPath} that compiled this expression.
     */
    private final boolean overrideDefaultParser;

    /**
     * Constructs a new instance.
     *
     * @param delegate              The delegate to wrap; must not be {@code null}.
     * @param overrideDefaultParser whether the {@link InputSource} document builds should use the pluggable parser lookup instead of the platform's built-in
     *                              parser.
     * @throws NullPointerException Thrown if {@code delegate} is {@code null}.
     */
    SecureXPathExpression(final XPathExpression delegate, final boolean overrideDefaultParser) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.overrideDefaultParser = overrideDefaultParser;
    }

    /**
     * {@inheritDoc}
     *
     * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
     *                                   configuration error} or if the implementation is not available or cannot be instantiated.
     */
    @Override
    public String evaluate(final InputSource source) throws XPathExpressionException {
        return delegate.evaluate(SecureXPath.parse(source, overrideDefaultParser));
    }

    /**
     * {@inheritDoc}
     *
     * @throws FactoryConfigurationError Thrown from a factory in case of a {@link java.util.ServiceConfigurationError service
     *                                   configuration error} or if the implementation is not available or cannot be instantiated.
     */
    @Override
    public Object evaluate(final InputSource source, final QName returnType) throws XPathExpressionException {
        SecureXPath.checkArguments(source, returnType);
        return delegate.evaluate(SecureXPath.parse(source, overrideDefaultParser), returnType);
    }

    @Override
    public String evaluate(final Object item) throws XPathExpressionException {
        return delegate.evaluate(item);
    }

    @Override
    public Object evaluate(final Object item, final QName returnType) throws XPathExpressionException {
        return delegate.evaluate(item, returnType);
    }

    /**
     * Evaluates the compiled expression against a securely parsed document using the provider's Java 9 result conversion.
     *
     * @param <T> The result type.
     * @param source The document to parse.
     * @param type The requested result class.
     * @return The typed result.
     * @throws NullPointerException if either argument is null. The source is left unread.
     * @throws XPathExpressionException if parsing or evaluation fails.
     * @since 1.1.2
     */
    public <T> T evaluateExpression(final InputSource source, final Class<T> type) throws XPathExpressionException {
        Objects.requireNonNull(type, "type");
        return evaluateExpression(SecureXPath.parse(source, overrideDefaultParser), type);
    }

    /**
     * Delegates the Java 9 typed evaluation for an existing context item.
     *
     * @param <T> The result type.
     * @param item The context item.
     * @param type The requested result class.
     * @return The typed result.
     * @throws XPathExpressionException if evaluation fails.
     * @since 1.1.2
     */
    public <T> T evaluateExpression(final Object item, final Class<T> type) throws XPathExpressionException {
        if (MH_evaluateExpression == null) {
            throw new UnsupportedOperationException("XPathExpression.evaluateExpression requires Java 9 or later");
        }
        return SecureXPath.invokeEvaluation(type, () -> MH_evaluateExpression.invokeExact(delegate, item, type));
    }
}
