/*
 * Modified by SoftInstigate for RESTHeart.
 * Taken from Undertow 2.4.4.Final, io.undertow.attribute.ExchangeAttributeWrapper.
 * Changes:
 * - moved to the package org.restheart.ported.undertow.attribute
 * - this file has no license header in the Undertow sources: it is covered by the Apache License 2.0 of the project, as its LICENSE.txt states
 */
package org.restheart.ported.undertow.attribute;

/**
 * Interface that can be used to wrap an exchange attribute.
 *
 * @author Stuart Douglas
 */
public interface ExchangeAttributeWrapper {

    ExchangeAttribute wrap(ExchangeAttribute attribute);

}
