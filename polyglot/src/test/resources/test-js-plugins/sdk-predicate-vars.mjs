import { defineInterceptor } from "restheart:sdk";

// reference plugin: a predicate with a variable of the permissions, read from each request
export default defineInterceptor({
    name: "sdkPredicateVarsInterceptor",
    description: "conformance: an interceptor whose predicate uses a variable",
    interceptPoint: "RESPONSE",
    contentKind: "json",
    predicate: "path-prefix('/sdk/predicate') and equals(@qparams['mark'], 'yes')",

    handle(req, res) {
        res.content = { ...res.content, predicateVars: true };
    }
});
