Feature: POST /stripe/portal with seats, the confirmation of a new quantity (#851)

# Only the paths that answer before calling Stripe: the test configuration has a fake secret key.
# The plan 'team' is per_seat with seats.max 5 (conf-overrides.yml); a team gets it through a signed
# customer.subscription webhook, as from a Stripe Checkout.

Background:
    * url baseUrl
    * configure followRedirects = false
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
    * def run = java.util.UUID.randomUUID().toString().substring(0, 8)
    * def ownerEmail = 'portal-seats-' + run + '@example.com'
    * def customerId = 'cus_portal_' + run
    * def owner = call read('helpers/register-verified.feature') { email: '#(ownerEmail)', teamName: 'Portal Seats Team' }
    * def teamId = typeof owner.teamId == 'string' ? owner.teamId : owner.teamId['$oid']
    * def authHeader = 'Bearer ' + owner.jwt

    # the Checkout links the team to its Stripe customer
    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    And request { "$set": { "stripe_customer_id": "#(customerId)" } }
    When method PATCH
    Then status 200

Scenario: seats that are not an integer are refused
    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { seats: 'three' }
    When method POST
    Then status 400

Scenario: seats without an active subscription are a conflict: they are chosen at checkout
    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { seats: 2 }
    When method POST
    Then status 409

Scenario: seats outside the bounds of the plan, or the current ones, are refused before Stripe
    * def event =
    """
    {
      id: '#("evt_portal_" + run)', object: 'event', api_version: '2026-07-29.dahlia', type: 'customer.subscription.created', created: 1700000000,
      data: { object: {
        id: '#("sub_" + customerId)', object: 'subscription', customer: '#(customerId)', status: 'active',
        cancel_at_period_end: false,
        items: { object: 'list', data: [ {
          id: '#("si_" + customerId)', object: 'subscription_item', quantity: 2,
          current_period_end: 1702592400,
          price: { id: 'price_test_team_monthly', object: 'price' } } ] } } }
    }
    """
    * def payload = karate.toString(event)
    # what Stripe has: the webhook reads the subscription from Stripe, not from the event (#853)
    * def stripeSub = karate.fromString(payload).data.object
    * call read('helpers/stripe-has.feature') { id: '#(stripeSub.id)', sub: '#(stripeSub)' }
    Given path '/stripe/webhook'
    And header Stripe-Signature = sign(webhookSecret, payload)
    And request payload
    When method POST
    Then status 200

    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { seats: 0 }
    When method POST
    Then status 400
    And match response.msg contains 'at least'

    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { seats: 6 }
    When method POST
    Then status 400
    And match response.msg contains 'at most 5'

    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { seats: 2 }
    When method POST
    Then status 400
    And match response.msg contains 'already 2'
