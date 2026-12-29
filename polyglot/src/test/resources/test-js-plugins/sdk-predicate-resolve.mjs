import { defineInterceptor } from "restheart:sdk";

// reference plugin: a predicate and resolve(): resolve() is asked only when the predicate holds
export default defineInterceptor({
    name: "sdkPredicateResolveInterceptor",
    description: "conformance: an interceptor with a predicate and resolve(), both must hold",
    interceptPoint: "RESPONSE",
    contentKind: "json",
    predicate: "path-prefix('/sdk/predicate')",

    handle(req, res) {
        res.content = { ...res.content, predicateAndResolve: true };
    },

    resolve(req, res) {
        // called for a request the predicate refused, it would mark the response of another service too
        res.header("X-Resolve-Asked", "yes");
        return req.query.both === "yes";
    }
});
