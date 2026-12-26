/*
 * HTTP/1.1 for the server of RESTHeart, on llhttp.
 *
 * The callbacks of llhttp stay in C: they write where each part of the request is into an array of
 * integers, that Java reads after a single call. No call goes from C back to Java.
 *
 * Offsets are relative to the start of the buffer of the connection, so that the buffer can move, when it
 * grows, between two calls.
 */
#include <stdint.h>
#include <string.h>
#include "llhttp.h"

/* The functions Java calls: the only ones the library exports. */
#if defined(_WIN32)
#define RH_EXPORT __declspec(dllexport)
#else
#define RH_EXPORT __attribute__((visibility("default")))
#endif

enum { METHOD_AT, METHOD_LEN, URL_AT, URL_LEN, MINOR, KEEP_ALIVE, CHUNKED, HEADERS, LENGTH_LOW, LENGTH_HIGH, FIRST_HEADER };
enum { RH_TOO_MANY_HEADERS = -1000 };

typedef struct {
  llhttp_t parser; /* first: a pointer to it is a pointer to the connection */
  const char *base;
  int32_t *out;
  int32_t capacity;
  int32_t too_many;
  int32_t in_value;
  char *body;
  int64_t body_len;
  int32_t complete;
} rh_h1;

static llhttp_settings_t settings;

static void span(rh_h1 *c, int at_index, const char *at, size_t len) {
  if (c->out[at_index + 1] == 0) c->out[at_index] = (int32_t) (at - c->base);
  c->out[at_index + 1] += (int32_t) len;
}

static int on_method(llhttp_t *p, const char *at, size_t len) { span((rh_h1 *) p, METHOD_AT, at, len); return 0; }
static int on_url(llhttp_t *p, const char *at, size_t len) { span((rh_h1 *) p, URL_AT, at, len); return 0; }

static int on_header_field(llhttp_t *p, const char *at, size_t len) {
  rh_h1 *c = (rh_h1 *) p;
  if (c->complete) return 0; /* a trailer: read and ignored */
  if (c->in_value || c->out[HEADERS] == 0) {
    int32_t i = FIRST_HEADER + 4 * c->out[HEADERS];
    if (i + 4 > c->capacity) { c->too_many = 1; return -1; }
    memset(c->out + i, 0, 4 * sizeof(int32_t));
    c->out[HEADERS]++;
    c->in_value = 0;
  }
  span(c, FIRST_HEADER + 4 * (c->out[HEADERS] - 1), at, len);
  return 0;
}

static int on_header_value(llhttp_t *p, const char *at, size_t len) {
  rh_h1 *c = (rh_h1 *) p;
  if (c->complete) return 0;
  c->in_value = 1;
  span(c, FIRST_HEADER + 4 * (c->out[HEADERS] - 1) + 2, at, len);
  return 0;
}

/* a header with an empty value has no on_header_value with bytes */
static int on_header_value_complete(llhttp_t *p) { ((rh_h1 *) p)->in_value = 1; return 0; }

static int on_headers_complete(llhttp_t *p) {
  rh_h1 *c = (rh_h1 *) p;
  c->complete = 1;
  c->out[MINOR] = llhttp_get_http_major(p) * 10 + llhttp_get_http_minor(p);
  c->out[KEEP_ALIVE] = llhttp_should_keep_alive(p);
  c->out[CHUNKED] = (p->flags & F_CHUNKED) != 0;
  int64_t length = (p->flags & F_CONTENT_LENGTH) ? (int64_t) p->content_length : -1;
  c->out[LENGTH_LOW] = (int32_t) length;
  c->out[LENGTH_HIGH] = (int32_t) (length >> 32);
  return HPE_PAUSED;
}

static int on_body(llhttp_t *p, const char *at, size_t len) {
  rh_h1 *c = (rh_h1 *) p;
  /* decoded in place: the data of a chunk never starts before the end of the data already decoded */
  memmove(c->body + c->body_len, at, len);
  c->body_len += (int64_t) len;
  return 0;
}

static int on_message_complete(llhttp_t *p) {
  ((rh_h1 *) p)->complete = 2;
  return HPE_PAUSED;
}

__attribute__((constructor)) static void prepare(void) {
  llhttp_settings_init(&settings);
  settings.on_method = on_method;
  settings.on_url = on_url;
  settings.on_header_field = on_header_field;
  settings.on_header_value = on_header_value;
  settings.on_header_value_complete = on_header_value_complete;
  settings.on_headers_complete = on_headers_complete;
  settings.on_body = on_body;
  settings.on_message_complete = on_message_complete;
}

RH_EXPORT int32_t rh_h1_size(void) { return (int32_t) sizeof(rh_h1); }

/* Ready for the next request. */
RH_EXPORT void rh_h1_reset(rh_h1 *c, int32_t *out) {
  memset(c, 0, sizeof(*c));
  llhttp_init(&c->parser, HTTP_REQUEST, &settings);
  memset(out, 0, FIRST_HEADER * sizeof(int32_t));
}

/*
 * Reads the head of a request from the bytes of the buffer between from and to, that follow those of the
 * previous call. Returns the offset after the head, 0 when more bytes are needed, a negative number when
 * the request is refused: minus the error of llhttp, or RH_TOO_MANY_HEADERS.
 */
RH_EXPORT int64_t rh_h1_head(rh_h1 *c, const char *base, int64_t from, int64_t to, int32_t *out, int32_t capacity) {
  c->base = base;
  c->out = out;
  c->capacity = capacity;
  llhttp_errno_t e = llhttp_execute(&c->parser, base + from, (size_t) (to - from));
  if (e == HPE_OK) return 0;
  if (e == HPE_PAUSED && c->complete) return llhttp_get_error_pos(&c->parser) - base;
  return c->too_many ? RH_TOO_MANY_HEADERS : -(int64_t) e;
}

/*
 * Decodes a piece of a chunked body in place, after rh_h1_head. result[0] is the number of bytes read,
 * result[1] of those decoded, now at the start of data. Returns 1 at the end of the body, 0 when there is
 * more, a negative number for an error.
 */
RH_EXPORT int32_t rh_h1_chunks(rh_h1 *c, char *data, int64_t len, int64_t *result) {
  c->body = data;
  c->body_len = 0;
  if (llhttp_get_errno(&c->parser) == HPE_PAUSED) llhttp_resume(&c->parser);
  llhttp_errno_t e = llhttp_execute(&c->parser, data, (size_t) len);
  result[1] = c->body_len;
  if (e == HPE_OK) { result[0] = len; return 0; }
  if (e == HPE_PAUSED && c->complete == 2) { result[0] = llhttp_get_error_pos(&c->parser) - data; return 1; }
  result[0] = 0;
  return -(int32_t) e;
}
