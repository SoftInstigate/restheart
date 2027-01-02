import { defineInterceptor } from "restheart:sdk";

// reference plugin: a mongo interceptor that changes the documents of a page where they are, with no res.content = ...
export default defineInterceptor({
    name: "sdkInPlaceInterceptor",
    description: "conformance: the content is changed in place, fields, arrays, guest objects by reference and extended JSON values",
    interceptPoint: "RESPONSE",
    contentKind: "mongo",
    predicate: "method(GET) and path('/test-sdk/inplace')",

    handle(req, res) {
        for (const doc of res.content) {
            // every step gives the same document when the interceptor runs twice on a response, as it can after a hot deploy
            doc.seen = true;
            doc.n = doc.n0 + 1;
            delete doc.secret;
            doc.tags.length = 1;
            doc.tags.push("z");
            doc.sub.x = "changed";

            // a guest object assigned to a field is that object: what changes after the assignment is in the content
            const extra = { step: 1 };
            doc.extra = extra;
            extra.step = 2;
            extra.same = doc.extra === extra;

            // a value of extended JSON writes back to the field it was read from
            doc.ref.$oid = "507f1f77bcf86cd799439012";
        }
    }
});
