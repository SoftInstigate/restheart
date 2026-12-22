/*-
 * ========================LICENSE_START=================================
 * form-handler
 * %%
 * Copyright (C) 2014 - 2026 SoftInstigate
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

package org.restheart.examples;

import java.io.IOException;
import java.util.function.Consumer;
import java.util.function.Function;

import org.restheart.exchange.BadRequestException;
import org.restheart.exchange.JsonResponse;
import org.restheart.exchange.ServiceRequest;
import org.restheart.http.HttpExchange;
import org.restheart.http.RequestBody;
import org.restheart.http.UrlEncodedForm;
import org.restheart.plugins.RegisterPlugin;
import org.restheart.plugins.Service;
import static org.restheart.utils.GsonUtils.object;
import org.restheart.utils.HttpStatus;


@RegisterPlugin(name = "formHandler", description = "handle a form post with UrlEncodedForm")
public class FormHandler implements Service<FormRequest, JsonResponse> {
    @Override
    public void handle(FormRequest req, JsonResponse res) {
        switch(req.method()) {
            case POST ->  {
                var out = object();
                req.content().fields().forEach((name, values) -> out.put(name, values.getFirst()));

                res.content(out);
            }
            case OPTIONS -> handleOptions(req);
            default -> res.status(HttpStatus.SC_METHOD_NOT_ALLOWED);
        }
    }

    @Override
    public Consumer<HttpExchange> requestInitializer() {
        return e -> FormRequest.init(e);
    }

    @Override
    public Consumer<HttpExchange> responseInitializer() {
        return e -> JsonResponse.init(e);
    }

    @Override
    public Function<HttpExchange, FormRequest> request() {
        return e -> FormRequest.of(e);
    }

    @Override
    public Function<HttpExchange, JsonResponse> response() {
        return e -> JsonResponse.of(e);
    }
}

class FormRequest extends ServiceRequest<UrlEncodedForm> {

    private FormRequest(HttpExchange exchange) {
        super(exchange);
    }

    public static FormRequest init(HttpExchange exchange) {
        return new FormRequest(exchange);
    }

    public static FormRequest of(HttpExchange exchange) {
        return of(exchange, FormRequest.class);
    }

    @Override
    public UrlEncodedForm parseContent(RequestBody body) throws IOException, BadRequestException {
        if (contentType() == null || !contentType().startsWith(UrlEncodedForm.CONTENT_TYPE)) {
            throw new BadRequestException("Not a form.", HttpStatus.SC_UNSUPPORTED_MEDIA_TYPE);
        }

        return UrlEncodedForm.parse(body.bytes(), contentType());
    }
}
