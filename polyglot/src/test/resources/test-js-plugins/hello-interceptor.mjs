export const options = {
    name: "helloWorldInterceptor",
    description: "modifies the response of helloWorldService",
    interceptPoint: "RESPONSE"
}

export function handle(req, res) {
    var body = JSON.parse(res.content());
    body.note = "modified by helloWorldInterceptor";
    res.content(JSON.stringify(body));
}

export function resolve(req) {
    return req.isHandledBy("helloWorldService") && req.isGet();
}
