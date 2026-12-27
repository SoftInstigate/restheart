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
package org.restheart.http;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.bson.BsonValue;
import org.restheart.exchange.PipelineInfo;
import org.restheart.exchange.ServiceRequest;
import org.restheart.exchange.ServiceResponse;
import org.restheart.metrics.MetricLabel;
import org.restheart.path.PathTemplateMatch;
import org.restheart.security.Account;
import org.restheart.security.BaseAclPermission;
import org.restheart.security.SecurityContext;

/**
 * The state RESTHeart keeps for a request between the handlers of its pipeline: one object for each
 * exchange, with a field for each piece of state, returned by {@link HttpExchange#state()}.
 *
 * <p>Only the framework uses it: plugins read and write this state with the methods of
 * {@link org.restheart.exchange.Request} and {@link org.restheart.exchange.Response}. What a plugin, or
 * a module, wants to add to a request without a field here goes in {@link HttpExchange#attachments()}.</p>
 *
 * <p>A field is null until the handler that owns it sets it. Not thread-safe: as the exchange, it
 * belongs to the thread that handles the request.</p>
 */
public final class ExchangeState {
    /** the request, once a service was chosen for it */
    public ServiceRequest<?> request;
    /** the response, once a service was chosen for the request */
    public ServiceResponse<?> response;
    /** which service, proxy or static resource handles the request */
    public PipelineInfo pipelineInfo;
    /** the service that handles the request: empty if none does, null if not looked up yet */
    public Optional<?> handlingService;
    /** what matched the path, when the path of the service is a template */
    public PathTemplateMatch pathTemplateMatch;
    /** the query string the client sent, before RESTHeart rebuilt it */
    public String originalQueryString;

    /** who is making the request, and how it was found out */
    public SecurityContext securityContext;
    /** the permission of the ACL that allowed the request */
    public BaseAclPermission matchingAclPermission;
    /** the element of the body the ACL is being checked against, for a request with many */
    public BsonValue aclElement;
    /** true if RESTHeart dispatched the request to itself */
    public Boolean inProcess;
    /** on whose behalf RESTHeart dispatched the request to itself */
    public Account inProcessPrincipal;

    /** the status code of the response, null if not set yet */
    public Integer statusCode;
    /** true if the request ended in an error */
    public boolean inError;
    /** true once the interceptors of the response ran */
    public boolean responseInterceptorsExecuted;
    /** true once the content of the request was read into it */
    public Boolean contentInjected;
    /** true once the handler that reads the content of the request ran */
    public Boolean contentInjectorRan;

    /** when the request arrived, in milliseconds since the epoch */
    public Long startTime;
    /** the logging context of the request, for the threads that go on with it */
    public Map<String, String> mdcContext;
    /** where the request is in the pipeline, for the logs: owned by RequestPhaseContext */
    public Object phaseInfo;
    /** the user a failed authentication was attempted for, for the metrics */
    public String attemptedUser;
    /** the labels a plugin adds to the metrics of the request */
    public List<MetricLabel> customMetricLabels;

    /** the parameters that handlers attach to the request for those that follow */
    public Map<String, Object> attachedParams;
    /** the X-Forwarded headers to add to the request, for a proxied resource */
    public Map<String, List<String>> xForwardedHeaders;

    /** the body of the request already read, or set in its place */
    public byte[] bufferedContent;
    /** how much of the body was read, and how much can be: owned by MeteredRequestBody */
    public Object requestBodyMeter;
    /** the content of a proxied request, changed by an interceptor */
    public MemorySegment proxyRequestContent;
    /** the content of a proxied response, changed by an interceptor */
    public MemorySegment proxyResponseContent;
    /** the content of a request of the MongoDB service, for the services that share it */
    public BsonValue mongoRequestContent;

    /** builds the request in place of the service */
    public Consumer<HttpExchange> customRequestInitializer;
    /** builds the response in place of the service */
    public Consumer<HttpExchange> customResponseInitializer;
}
