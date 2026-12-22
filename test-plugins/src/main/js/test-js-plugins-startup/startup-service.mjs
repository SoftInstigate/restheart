import { defineService } from "restheart:sdk";

// deployed while the plugins are initialized, before RESTHeart starts its HTTP server (#868)
export default defineService({
    name: "startupService",
    description: "a service found in the plugins directory at startup",
    uri: "/deployed-at-startup",
    secured: false,
    contentKind: "string",

    handle(req, res) {
        res.text("here from the start");
    }
});
