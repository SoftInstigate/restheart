import { defineInterceptor } from "restheart:sdk";

// reference plugin: a predicate and no resolve(): the server decides alone, without running the plugin
export default defineInterceptor({
    name: "sdkPredicateOnlyInterceptor",
    description: "conformance: an interceptor that says which requests it applies to with a predicate",
    interceptPoint: "RESPONSE",
    contentKind: "json",
    predicate: "path-prefix('/sdk/predicate') and method(GET)",

    handle(req, res) {
        res.content = { ...res.content, predicateOnly: true };
    }
});
