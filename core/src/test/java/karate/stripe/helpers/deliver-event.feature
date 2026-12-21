@ignore
Feature: helper — delivers a signed Stripe event to POST /stripe/webhook

# Args: { type: 'customer.subscription.updated', object: { ...data.object... } }
# Optional: eventId, eventCreated (the event's own timestamp; it must not matter, #853).
# Returns: delivered (the HTTP status the webhook answered).

Scenario:
    * def webhookSecret = 'whsec_test_secret_for_karate_tests'
    * def sign =
    """
    function(secret, payload) {
      var timestamp = Math.floor(new Date().getTime() / 1000);
      var signedPayload = timestamp + '.' + payload;
      var SecretKeySpec = Java.type('javax.crypto.spec.SecretKeySpec');
      var Mac = Java.type('javax.crypto.Mac');
      var mac = Mac.getInstance('HmacSHA256');
      mac.init(new SecretKeySpec(secret.getBytes(), 'HmacSHA256'));
      var hmacBytes = mac.doFinal(signedPayload.getBytes());
      var hex = '';
      for (var i = 0; i < hmacBytes.length; i++) {
        var b = hmacBytes[i] & 0xff;
        var s = b.toString(16);
        if (s.length === 1) s = '0' + s;
        hex += s;
      }
      return 't=' + timestamp + ',v1=' + hex;
    }
    """
    * def evtId = karate.get('eventId', 'evt_' + java.util.UUID.randomUUID())
    * def evtCreated = karate.get('eventCreated', 1700000000)
    * def event = { id: '#(evtId)', object: 'event', api_version: '2026-07-29.dahlia', type: '#(type)', created: '#(evtCreated)', data: { object: '#(object)' } }
    * def payload = karate.toString(event)

    Given url 'http://localhost:8080'
    And path '/stripe/webhook'
    And header Stripe-Signature = sign(webhookSecret, payload)
    And request payload
    When method POST
    * def delivered = responseStatus
