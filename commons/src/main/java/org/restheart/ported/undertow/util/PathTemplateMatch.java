/*
 * JBoss, Home of Professional Open Source.
 * Copyright 2014 Red Hat, Inc., and individual contributors
 * as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

/*
 * Modified by SoftInstigate for RESTHeart.
 * Taken from Undertow 2.4.4.Final, io.undertow.util.PathTemplateMatch.
 * Changes:
 * - moved to the package org.restheart.ported.undertow.util
 * - the ATTACHMENT_KEY constant, an io.undertow.util.AttachmentKey, removed
 */
package org.restheart.ported.undertow.util;

import java.util.Map;

/**
 * The result of a path template match.
 *
 * @author Stuart Douglas
 */
public class PathTemplateMatch {

    private final String matchedTemplate;
    private final Map<String, String> parameters;

    public PathTemplateMatch(String matchedTemplate, Map<String, String> parameters) {
        this.matchedTemplate = matchedTemplate;
        this.parameters = parameters;
    }

    public String getMatchedTemplate() {
        return matchedTemplate;
    }

    public Map<String, String> getParameters() {
        return parameters;
    }

}
