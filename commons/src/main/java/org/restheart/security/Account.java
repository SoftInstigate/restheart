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
package org.restheart.security;

import java.security.Principal;
import java.util.Set;

/**
 * An authenticated identity: a principal and its roles.
 *
 * <p>An {@link org.restheart.plugins.security.AuthMechanism} produces it, with the help of an
 * {@link org.restheart.plugins.security.Authenticator}, and the pipeline keeps it on the request,
 * where services, interceptors and authorizers read it with {@code request.account()}.</p>
 */
public interface Account {
    /**
     * @return the principal, whose name identifies the account
     */
    Principal getPrincipal();

    /**
     * @return the roles of the account, never null
     */
    Set<String> getRoles();
}
