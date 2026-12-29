import { defineService } from "restheart:sdk";

// reference plugin: the service the interceptors with a predicate apply to
export default defineService({
    name: "sdkPredicate",
    description: "conformance: a json service for the interceptors that declare a predicate",
    uri: "/sdk/predicate",
    secured: false,
    contentKind: "json",

    handle(req, res) {
        res.json({ ok: true });
    }
});
