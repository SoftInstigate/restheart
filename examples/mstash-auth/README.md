# m-stash authentication for RESTHeart

This example verifies m-stash bearer tokens with `/v1/auth/verify` and authenticates a RESTHeart account for one configured m-stash app. It requires no changes to RESTHeart core or m-stash.

**Authentication is not authorization.** The plugin grants every verified account the fixed `mstash-user` role; it does not grant that role access to any resource, scope documents to the user, or prevent users from changing ownership fields. Configure and test RESTHeart ACLs separately before exposing data. Do not use this prototype as a production authorization policy.

## Build and test

Use Java 25. From the repository root:

```bash
./mvnw install -pl commons -am -DskipTests -Dquick
./mvnw -f examples/mstash-auth/pom.xml package
```

The tests use a local HTTP stub; they do not contact m-stash or require MongoDB.

## Configure

Copy `examples/mstash-auth/target/mstash-auth.jar` into RESTHeart's plugins directory and configure an override:

```yaml
/mStashAuthMechanism:
  enabled: true
  verification-url: https://m-stash.com/v1/auth/verify
  app-key: pk_YOUR_PUBLISHABLE_KEY
  # Optional additional check against an independently obtained app ID:
  # app-id: YOUR_APP_ID

# Both mechanisms consume Bearer tokens. Disable the built-in JWT mechanism
# when using this prototype, unless their routing is explicitly separated.
/jwtAuthenticationMechanism/enabled: false
```

The configured app key is sent to m-stash on every verification; m-stash binds the token to that app. Optionally, set `app-id` to an independently obtained ID for an additional check. The verification URL must be a trusted m-stash deployment and use HTTPS, except for localhost during development. Redirects are not followed.

Verification makes a synchronous network request on every authentication attempt and is not cached. A five-second HTTP request and connection timeout is configured. If m-stash is unavailable or returns an invalid response, authentication fails with 401 and the server logs a warning without logging the token. Consider the latency, availability and throughput implications before deployment.

Send `Authorization: Bearer <m-stash-token>` to RESTHeart. The plugin sends the configured app key and token to m-stash, rejects verification errors and app-ID mismatches, and exposes the verified `uid` and `appId` as `@user.uid` and `@user.appId` for ACLs. It deliberately does not map m-stash's `admin` role to a RESTHeart role.

Choose ACLs that enforce the access you need, and review other enabled authentication mechanisms so an alternative credential cannot bypass your intended policy. A working login by itself does **not** make a MongoDB collection safe to expose. See the [RESTHeart authentication documentation](https://restheart.org/docs/security/authentication) for its authentication model.

## Local smoke test

For a disposable standalone instance only, add the following to the override file above. This replaces the file-based permissions and allows the m-stash role to access only the secured ping service; it does not grant database access.

```yaml
/ping/secured: true
/fileAclAuthorizer:
  enabled: true
  permissions:
    - role: mstash-user
      predicate: path('/ping') and method(GET)
      priority: 0
```

Build RESTHeart, copy the plugin, and start it with that override:

```bash
./mvnw package -DskipTests -Dquick
cp examples/mstash-auth/target/mstash-auth.jar core/target/plugins/
java -jar core/target/restheart.jar -s -o /absolute/path/to/overrides.yml
```

Then send a bearer token obtained from the configured m-stash app:

```bash
printf 'header = "Authorization: Bearer %s"\n' "$MSTASH_TOKEN" \
  | curl --config - -i http://localhost:8080/ping

# The same identity is not allowed to use the secured roles service:
printf 'header = "Authorization: Bearer %s"\n' "$MSTASH_TOKEN" \
  | curl --config - -i http://localhost:8080/roles
```

An accepted token should return 200 for `/ping` and 403 for `/roles`. A missing or invalid token should return 401. Keep bearer tokens out of shared shell histories and never put them in the override file.

## How it works

`MStashAuthMechanism` implements RESTHeart's `AuthMechanism` plugin interface. On each bearer-token request it calls the configured verifier and accepts only an active response with nonempty string `uid` and `appId` claims. It assigns the verified identity the `mstash-user` role; it does not trust or map roles returned by m-stash. Its Bearer challenge is added alongside challenges from other enabled mechanisms.
