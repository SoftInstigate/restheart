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

    # the interval of the subscription, month or year, is in GET /stripe/subscription (#854)
    Given path '/stripe/subscription'
    And header Authorization = authHeader
    When method GET
    Then status 200
    And match response.plan == 'team'
    And match response.interval == 'month'

    # the plan 'team' has a monthly price only: there is no yearly one to change to (#855)
    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { interval: 'year' }
    When method POST
    Then status 409
    And match response.msg contains 'no price billed by the year'

    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { interval: 'month' }
    When method POST
    Then status 400
    And match response.msg contains 'already billed by the month'

    # sync now (#857): back from Stripe's page with 3 seats, the state is read from Stripe at once,
    # with no webhook
    * def threeSeats = karate.fromString(payload).data.object
    * set threeSeats.items.data[0].quantity = 3
    * call read('helpers/stripe-has.feature') { id: '#(threeSeats.id)', sub: '#(threeSeats)' }
    Given path '/stripe/subscription'
    And header Authorization = authHeader
    When method POST
    Then status 200
    And match response.seats.limit == 3
    And match response.plan == 'team'

    # a state just read is served as it is: Stripe is not asked again at every read
    * set threeSeats.items.data[0].quantity = 4
    * call read('helpers/stripe-has.feature') { id: '#(threeSeats.id)', sub: '#(threeSeats)' }
    Given path '/stripe/subscription'
    And header Authorization = authHeader
    When method GET
    Then status 200
    And match response.seats.limit == 3

    # a state Stripe was last asked about more than a day ago is read again when it is served:
    # an event that never arrived is made up for (#857)
    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    And request { "$set": { "subscription.synced_at": { "$date": 1700000000000 } } }
    When method PATCH
    Then status 200
    Given path '/stripe/subscription'
    And header Authorization = authHeader
    When method GET
    Then status 200
    And match response.seats.limit == 4

Scenario: what to open is checked before Stripe: the interval, the page, and the two together (#855)
    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { interval: 'week' }
    When method POST
    Then status 400
    And match response.msg contains "'interval' must be 'month' or 'year'"

    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { flow: 'invoices' }
    When method POST
    Then status 400
    And match response.msg contains "'flow' must be one of"

    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { flow: 'subscription_cancel', seats: 2 }
    When method POST
    Then status 400
    And match response.msg contains 'cannot come with'

    # no subscription yet: nothing to change, to update or to cancel
    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { interval: 'year' }
    When method POST
    Then status 409

    Given path '/stripe/portal'
    And header Authorization = authHeader
    And request { flow: 'subscription_cancel' }
    When method POST
    Then status 409
    And match response.msg contains 'no active subscription'

Scenario: GET /stripe/portal/invoices lists the invoices Stripe has for the team, without the drafts (#855)
    * def paid = { customer: '#(customerId)', number: 'KRT-0001', created: 1700000000, status: 'paid', total: 610, currency: 'eur', hosted_invoice_url: 'https://invoice.stripe.example/i/1', invoice_pdf: 'https://invoice.stripe.example/i/1/pdf' }
    * def draft = { customer: '#(customerId)', number: null, created: 1700000100, status: 'draft', total: 610, currency: 'eur' }
    Given path '/test-stripe/invoices/in_' + run + '_1'
    And request paid
    When method PUT
    Then status 200
    Given path '/test-stripe/invoices/in_' + run + '_2'
    And request draft
    When method PUT
    Then status 200

    Given path '/stripe/portal/invoices'
    And header Authorization = authHeader
    When method GET
    Then status 200
    And match response == '#[1]'
    And match response[0].number == 'KRT-0001'
    And match response[0].status == 'paid'
    And match response[0].total == 610
    And match response[0].url == 'https://invoice.stripe.example/i/1'
    And match response[0].pdf == 'https://invoice.stripe.example/i/1/pdf'

    Given path '/stripe/portal/invoices'
    And header Authorization = authHeader
    And param limit = 500
    When method GET
    Then status 400

    Given path '/stripe/portal/invoices'
    When method GET
    Then status 401
