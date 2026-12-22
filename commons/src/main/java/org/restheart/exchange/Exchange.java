/*-
 * ========================LICENSE_START=================================
 * restheart-commons
 * %%
 * Copyright (C) 2019 - 2026 SoftInstigate
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * =========================LICENSE_END==================================
 */
package org.restheart.exchange;

import org.restheart.security.SecurityContext;

/**
 * The root class in the RESTHeart exchange hierarchy.
 * <p>
 * An exchange wraps HttpExchange to provide simplified and unified
 * access to elements of HTTP requests and responses, such as query parameters, headers,
 * and content. This abstraction layer enables consistent handling of different content
 * types and processing scenarios across the RESTHeart framework.
 * </p>
 * <p>
 * The Exchange class serves as the foundation for all request and response handling
 * in RESTHeart, providing:
 * <ul>
 * <li>Content type detection and validation</li>
 * <li>Authentication and authorization status checking</li>
 * <li>Error state management</li>
 * <li>Response interceptor lifecycle management</li>
 * <li>Common utility methods for HTTP processing</li>
 * </ul>
 * </p>
 * <p>
 * The class hierarchy extends from Exchange to specialized request and response
 * implementations that handle specific content types (JSON, BSON, binary, etc.)
 * and processing scenarios (service, proxy, static resource).
 * </p>
 *
 * @author Andrea Di Cesare {@literal <andrea@softinstigate.com>}
 * @param <T> the type of content handled by this exchange
 */
public abstract class Exchange<T> {

    /** MIME type for HAL+JSON (Hypertext Application Language) responses. */
    public static final String HAL_JSON_MEDIA_TYPE = "application/hal+json";

    /** MIME type for standard JSON content. */
    public static final String JSON_MEDIA_TYPE = "application/json";

    /** MIME type for XHTML content. */
    public static final String XHTML_MEDIA_TYPE = "application/xhtml+xml";

    /** MIME type for XML content. */
    public static final String XML_MEDIA_TYPE = "application/xml";

    /** MIME type for PDF documents. */
    public static final String APPLICATION_PDF_TYPE = "application/pdf";

    /** MIME type for plain text content. */
    public static final String TEXT_PLAIN_CONTENT_TYPE = "text/plain";

    /** MIME type for HTML content. */
    public static final String HTML_CONTENT_TYPE = "text/html";

    /** MIME type for XML content. */
    public static final String XML_CONTENT_TYPE = "text/xml";

    /** MIME type for URL-encoded form data. */
    public static final String FORM_URLENCODED = "application/x-www-form-urlencoded";

    /** MIME type for multipart form data (typically used for file uploads). */
    public static final String MULTIPART = "multipart/form-data";

    /** Attachment key for tracking error state in the HTTP exchange. */
    protected static final String IN_ERROR_KEY = "restheart.in-error";

    /** Attachment key for tracking whether response interceptors have been executed. */
    private static final String RESPONSE_INTERCEPTOR_EXECUTED = "restheart.response-interceptors-executed";

    /** Maximum content size allowed for request/response bodies (16 MB). */
    public static final int MAX_CONTENT_SIZE = 16 * 1024 * 1024; // 16Mbyte

    /** The exchange of RESTHeart that this Exchange reads and writes, see {@link org.restheart.http.HttpExchange} */
    protected final org.restheart.http.HttpExchange http;

    /**
     * Constructs a new Exchange wrapping the given HttpExchange.
     * <p>
     * This constructor is protected and should only be called by subclasses.
     * It initializes the exchange wrapper with the provided exchange, enabling simplified access to HTTP request and response data.
     * </p>
     *
     * @param exchange the HttpExchange to wrap
     */
    public Exchange(org.restheart.http.HttpExchange exchange) {
        this.http = exchange;
    }

    /**
     * @param exchange the exchange of the request
     * @return true if the request is in error
     */
    public static boolean isInError(final org.restheart.http.HttpExchange exchange) {
        return ((Boolean) exchange.attachments().get(IN_ERROR_KEY)) != null && ((Boolean) exchange.attachments().get(IN_ERROR_KEY));
    }

    /**
     * The attachment that holds the security context of a request.
     */
    public static final String SECURITY_CONTEXT = "restheart.security-context";

    /**
     * @param exchange the exchange of the request
     * @return the security context of the request, or null before the security handlers ran
     */
    public static void securityContext(final org.restheart.http.HttpExchange exchange, final SecurityContext securityContext) {
        exchange.attachments().put(SECURITY_CONTEXT, securityContext);
    }

    /**
     * @param exchange the exchange of the request
     * @return the security context of the request, or null before the security handlers ran
     */
    public static SecurityContext securityContext(final org.restheart.http.HttpExchange exchange) {
        return (SecurityContext) exchange.attachments().get(SECURITY_CONTEXT);
    }

    /**
     * @param exchange the exchange of the request, marked as in error
     */
    public static void markInError(final org.restheart.http.HttpExchange exchange) {
        exchange.attachments().put(IN_ERROR_KEY, true);
    }

    /**
     * @param exchange the exchange of the request
     * @return true if the response interceptors have already run
     */
    public static boolean responseInterceptorsExecuted(final org.restheart.http.HttpExchange exchange) {
        return Boolean.TRUE.equals(exchange.attachments().get(RESPONSE_INTERCEPTOR_EXECUTED));
    }

    /**
     * @param exchange the exchange of the request, whose response interceptors have run
     */
    public static void markResponseInterceptorsExecuted(final org.restheart.http.HttpExchange exchange) {
        exchange.attachments().put(RESPONSE_INTERCEPTOR_EXECUTED, true);
    }

    /**
     * The exchange of the server this request and response are built on.
     *
     * <p>For the framework and for the server: a plugin reads and writes the request and the
     * response through {@link Request} and {@link Response}.</p>
     *
     * @return the HttpExchange
     */
    public org.restheart.http.HttpExchange http() {
        return http;
    }

    /**
     * Returns the content type of this exchange.
     * <p>
     * This abstract method must be implemented by subclasses to provide
     * access to the appropriate content type, whether from request or
     * response headers depending on the exchange type.
     * </p>
     *
     * @return the content type string, or null if not specified
     */
    public abstract String contentType();

    /**
     * Checks if the content type is JSON.
     * <p>
     * True for {@code application/json}, any media type with the {@code +json}
     * structured syntax suffix (RFC 6839), e.g. {@code application/problem+json},
     * and the legacy aliases {@code text/x-json} and {@code application/jsonrequest};
     * parameters like {@code charset} are ignored and the comparison is case-insensitive.
     * </p>
     *
     * @return true if the content type is JSON, false otherwise
     * @see #isJsonMediaType(String)
     */
    public boolean isContentTypeJson() {
        return isJsonMediaType(contentType());
    }

    /**
     * Returns the essence of a media type: the lowercase {@code type/subtype}, without parameters.
     *
     * @param contentType a Content-Type header value, possibly null
     * @return the lowercase {@code type/subtype}, or null if the value is null or blank
     * @since 9.15.0
     */
    public static String mediaType(String contentType) {
        if (contentType == null) {
            return null;
        }

        final int semi = contentType.indexOf(';');
        final var mt = (semi < 0 ? contentType : contentType.substring(0, semi)).trim();

        return mt.isEmpty() ? null : mt.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Checks if a Content-Type value denotes JSON: {@code application/json}, a media type
     * with the {@code +json} structured syntax suffix (RFC 6839), or one of the legacy
     * aliases {@code text/x-json} and {@code application/jsonrequest}.
     *
     * @param contentType a Content-Type header value, possibly null
     * @return true if it denotes JSON
     * @since 9.15.0
     */
    public static boolean isJsonMediaType(String contentType) {
        final var mt = mediaType(contentType);

        if (mt == null) {
            return false;
        }

        return switch (mt) {
            case JSON_MEDIA_TYPE, "text/x-json", "application/jsonrequest" -> true;
            default -> {
                final int slash = mt.indexOf('/');
                // type and subtype must not be empty, e.g. reject "/+json" and "application/+json"
                yield slash > 0 && mt.endsWith("+json") && mt.length() - slash - 1 > "+json".length();
            }
        };
    }

    /**
     * Checks if this exchange is in an error state.
     * <p>
     * This method examines the exchange's error flag to determine if an
     * error condition has been flagged during processing. It provides
     * instance-level access to the error state.
     * </p>
     *
     * @return true if the exchange is in an error state, false otherwise
     */
    public boolean isInError() {
        return ((Boolean) http.attachments().get(IN_ERROR_KEY)) != null
                && (boolean) ((Boolean) http.attachments().get(IN_ERROR_KEY));
    }

    /**
     * Sets the error state for this exchange.
     * <p>
     * This method allows setting or clearing the error flag for the exchange.
     * When set to true, it indicates that an error condition has occurred
     * during processing. When set to false, it clears any previous error state.
     * </p>
     *
     * @param inError true to mark the exchange as errored, false to clear error state
     */
    public void inError(boolean inError) {
        http.attachments().put(IN_ERROR_KEY, inError);
    }

    /**
     * Checks if the content type is XML.
     * <p>
     * This helper method determines if the content type is XML, checking for
     * both text/xml and application/xml MIME types, with or without additional
     * parameters like charset specifications.
     * </p>
     *
     * @return true if the content type is XML, false otherwise
     */
    public boolean isContentTypeXml() {
        return "text/xml".equals(contentType())
                || (contentType() != null && contentType().startsWith("text/xml;"))
                || "application/xml".equals(contentType())
                || (contentType() != null && contentType().startsWith("application/xml;"));
    }

    /**
     * Checks if the content type is text-based.
     * <p>
     * This helper method determines if the content type indicates text content
     * by checking if it starts with "text/". This includes text/plain, text/html,
     * text/xml, and other text-based MIME types.
     * </p>
     *
     * @return true if the content type is text-based, false otherwise
     */
    public boolean isContentTypeText() {
        return contentType() != null && contentType().startsWith("text/");
    }

    /**
     * Whether this exchange entered the handler chain in-process, through
     * {@link org.restheart.utils.InProcessDispatcher}, rather than from a listener.
     * <p>
     * Only handlers whose work makes sense for an external client alone (request
     * logging, CORS, metering) should consult this; security, interceptors and
     * services treat an in-process request exactly like any other.
     * </p>
     *
     * @return true if the request was dispatched in-process
     */
    public boolean isInProcess() {
        return isInProcess(http);
    }

    /**
     * @param exchange the exchange of the request
     * @return true if the request was dispatched by RESTHeart to itself
     */
    public static boolean isInProcess(final org.restheart.http.HttpExchange exchange) {
        return Boolean.TRUE.equals(exchange.attachments().get(org.restheart.utils.InProcessDispatcher.IN_PROCESS));
    }

    /**
     * Checks if the content type is form-encoded or multipart for this exchange.
     * <p>
     * This instance method provides convenient access to form content type
     * checking for the current exchange, delegating to the static utility method.
     * </p>
     *
     * @return true if the content type is form-encoded or multipart, false otherwise
     */
    public boolean isContentTypeFormOrMultipart() {
        return isContentTypeFormOrMultipart(http);
    }

    /**
     * @param exchange the exchange of the request
     * @return true if the request is a form, URL-encoded or multipart
     */
    public static boolean isContentTypeFormOrMultipart(final org.restheart.http.HttpExchange exchange) {
        final var mt = mediaType(exchange.requestHeaders().first("Content-Type"));
        return FORM_URLENCODED.equals(mt) || MULTIPART.equals(mt);
    }

    /**
     * @param exchange the exchange of the request
     * @return true if the request is a multipart form, whatever the parameters and the case of its content type
     * @since 9.15.0
     */
    public static boolean isContentTypeMultipartFormData(final org.restheart.http.HttpExchange exchange) {
        return MULTIPART.equals(mediaType(exchange.requestHeaders().first("Content-Type")));
    }

    /**
     * Checks if the content type is PDF.
     * <p>
     * This helper method determines if the content type is application/pdf
     * or starts with application/pdf (allowing for additional parameters
     * like charset specifications).
     * </p>
     *
     * @return true if the content type is PDF, false otherwise
     */
    public boolean isContentTypePdf() {
        return APPLICATION_PDF_TYPE.equals(contentType())
                || (contentType() != null && contentType().startsWith(APPLICATION_PDF_TYPE + ";"));
    }

    /**
     * Checks if the content type is HTML.
     * <p>
     * This helper method determines if the content type is text/html
     * or starts with text/html (allowing for additional parameters
     * like charset specifications).
     * </p>
     *
     * @return true if the content type is HTML, false otherwise
     */
    public boolean isContentTypeHtml() {
        return "text/html".equals(contentType())
                || (contentType() != null && contentType().startsWith("text/html;"));
    }

    /**
     * Checks if the content type is XHTML.
     * <p>
     * This helper method determines if the content type is application/xhtml+xml
     * or starts with application/xhtml+xml (allowing for additional parameters
     * like charset specifications).
     * </p>
     *
     * @return true if the content type is XHTML, false otherwise
     */
    public boolean isContentTypeXhtml() {
        return "application/xhtml+xml".equals(contentType())
                || (contentType() != null && contentType().startsWith("application/xhtml+xml;"));
    }

    /**
     * Checks if the content type is HAL+JSON.
     * <p>
     * This helper method determines if the content type is application/hal+json
     * or starts with application/hal+json (allowing for additional parameters
     * like charset specifications).
     * </p>
     *
     * @return true if the content type is HAL+JSON, false otherwise
     */
    public boolean isContentTypeHalJson() {
        return HAL_JSON_MEDIA_TYPE.equals(contentType())
                || (contentType() != null && contentType().startsWith(HAL_JSON_MEDIA_TYPE + ";"));
    }

    /**
     * Checks if the content type is text/plain.
     * <p>
     * This helper method determines if the content type is text/plain
     * or starts with text/plain (allowing for additional parameters
     * like charset specifications).
     * </p>
     *
     * @return true if the content type is text/plain, false otherwise
     */
    public boolean isContentTypeTextPlain() {
        return TEXT_PLAIN_CONTENT_TYPE.equals(contentType())
                || (contentType() != null && contentType().startsWith(TEXT_PLAIN_CONTENT_TYPE + ";"));
    }

    /**
     * Checks if the content type is application/octet-stream.
     * <p>
     * This helper method determines if the content type is application/octet-stream
     * or starts with application/octet-stream (allowing for additional parameters
     * like charset specifications).
     * </p>
     *
     * @return true if the content type is application/octet-stream, false otherwise
     */
    public boolean isContentTypeApplicationOctetStream() {
        return "application/octet-stream".equals(contentType())
                || (contentType() != null && contentType().startsWith("application/octet-stream;"));
    }

    /**
     * Checks if the content type is application/x-www-form-urlencoded.
     * <p>
     * This helper method determines if the content type is application/x-www-form-urlencoded
     * or starts with application/x-www-form-urlencoded (allowing for additional parameters
     * like charset specifications).
     * </p>
     *
     * @return true if the content type is application/x-www-form-urlencoded, false otherwise
     */
    public boolean isContentTypeApplicationXWwwFormUrlEncoded() {
        return FORM_URLENCODED.equals(contentType())
                || (contentType() != null && contentType().startsWith(FORM_URLENCODED + ";"));
    }

    /**
     * Checks if this exchange represents an authenticated request.
     * <p>
     * This method examines the security context to determine if the request
     * has been successfully authenticated. It provides instance-level access
     * to authentication status checking.
     * </p>
     *
     * @return true if the request is authenticated, false otherwise
     */
    public boolean isAuthenticated() {
        return securityContext(http) != null
                && securityContext(http).account() != null;
    }

    /**
     * Checks if the authenticated account has the specified role.
     * <p>
     * This method determines if the currently authenticated account (if any)
     * has been assigned the specified role. It returns false if the request
     * is not authenticated, if no roles are assigned, or if the specified
     * role is not among the account's roles.
     * </p>
     *
     * @param role the role name to check for
     * @return true if the authenticated account has the specified role, false otherwise
     */
    public boolean isAccountInRole(String role) {
        if (!isAuthenticated()) {
            return false;
        } else if (securityContext(http).account().roles() == null) {
            return false;
        } else {
            return securityContext(http).account().roles().contains(role);
        }
    }
}
