import { defineInterceptor } from "restheart:sdk";

// reference plugin: never deployed, its predicate does not parse; were it deployed, every response of the
// json services would have the field
export default defineInterceptor({
    name: "sdkPredicateWrongInterceptor",
    description: "conformance: an interceptor with a wrong predicate is refused",
    interceptPoint: "RESPONSE",
    contentKind: "json",
    predicate: "path-prefix('/sdk/predicate' and method(",

    handle(req, res) {
        res.content = { ...res.content, wrongPredicate: true };
    }
});
