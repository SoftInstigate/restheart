import { defineService } from "restheart:sdk";

// in a directory that is deleted and replaced while RESTHeart runs
export default defineService({
    name: "replacedService",
    description: "a service in a plugins directory that is replaced",
    uri: "/replaced",
    secured: false,
    contentKind: "string",

    handle(req, res) {
        res.text("replaced:");
    }
});
