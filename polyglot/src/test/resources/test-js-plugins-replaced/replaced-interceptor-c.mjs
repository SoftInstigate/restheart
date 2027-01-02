import { defineInterceptor } from "restheart:sdk";

// adds its letter to the response: a letter that is there twice says the interceptor was deployed twice
export default defineInterceptor({
    name: "replacedInterceptorC",
    description: "an interceptor in a plugins directory that is replaced",
    interceptPoint: "RESPONSE",
    contentKind: "string",

    handle(req, res) {
        res.content = `${res.content}c`;
    },

    resolve(req, res) {
        return req.isHandledBy("replacedService");
    }
});
