Feature: seats.auto-license — members get the free seats by themselves (#850)

# The 'crew' plan (conf-overrides.yml) is per_seat with auto-license: true. A team gets it through a
# signed customer.subscription webhook, as from a Stripe Checkout; then members join by invitation.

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
    # a customer.subscription event on the crew plan with the given seats
    * def subscriptionEvent =
    """
    function(type, id, customer, seats, created) {
      return {
        id: id, object: 'event', api_version: '2026-07-29.dahlia', type: type, created: created,
        data: { object: {
          id: 'sub_' + customer, object: 'subscription', customer: customer, status: 'active',
          cancel_at_period_end: false,
          items: { object: 'list', data: [ {
            id: 'si_' + customer, object: 'subscription_item', quantity: seats,
            current_period_end: 1702592400,
            price: { id: 'price_test_crew_monthly', object: 'price' } } ] } } }
      };
    }
    """
    * def licensedOf =
    """
    function(team) {
      var out = {};
      team.members.forEach(function(m) { out[m.userId] = m.licensed === true; });
      return out;
    }
    """

Scenario: the trial gives the owner a seat, invited members take the free ones, seats added in the portal go to who has none
    * def run = java.util.UUID.randomUUID().toString().substring(0, 8)
    * def ownerEmail = 'crew-owner-' + run + '@example.com'
    * def firstEmail = 'crew-first-' + run + '@example.com'
    * def secondEmail = 'crew-second-' + run + '@example.com'
    * def customerId = 'cus_crew_' + run

    * def owner = call read('helpers/register-verified.feature') { email: '#(ownerEmail)', teamName: 'Crew Team' }
    * def first = call read('helpers/register-verified.feature') { email: '#(firstEmail)', teamName: 'First Own Team' }
    * def second = call read('helpers/register-verified.feature') { email: '#(secondEmail)', teamName: 'Second Own Team' }
    * def teamId = typeof owner.teamId == 'string' ? owner.teamId : owner.teamId['$oid']

    # the Checkout links the team to its Stripe customer
    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    And request { "$set": { "stripe_customer_id": "#(customerId)" } }
    When method PATCH
    Then status 200

    # 1. the trial starts with 2 seats: the owner, the only member, gets one
    * def payload = karate.toString(subscriptionEvent('customer.subscription.created', 'evt_crew_created_' + run, customerId, 2, 1700000000))
    # what Stripe has: the webhook reads the subscription from Stripe, not from the event (#853)
    * def stripeSub = karate.fromString(payload).data.object
    * call read('helpers/stripe-has.feature') { id: '#(stripeSub.id)', sub: '#(stripeSub)' }
    Given path '/stripe/webhook'
    And header Stripe-Signature = sign(webhookSecret, payload)
    And request payload
    When method POST
    Then status 200

    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match response.subscription.plan == 'crew'
    And match licensedOf(response)[ownerEmail] == true

    # 2. the first invited member takes the free seat on joining
    * call read('helpers/invite-accept.feature') { ownerJwt: '#(owner.jwt)', inviteeJwt: '#(first.jwt)', email: '#(firstEmail)' }

    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match licensedOf(response)[firstEmail] == true

    # 3. the second joins with every seat taken: no licence, and the seats are not exceeded
    * call read('helpers/invite-accept.feature') { ownerJwt: '#(owner.jwt)', inviteeJwt: '#(second.jwt)', email: '#(secondEmail)' }

    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match licensedOf(response)[secondEmail] == false
    And match licensedOf(response)[ownerEmail] == true
    And match licensedOf(response)[firstEmail] == true

    # 4. a seat added in the portal goes to the member without one
    * def updated = karate.toString(subscriptionEvent('customer.subscription.updated', 'evt_crew_updated_' + run, customerId, 3, 1700000100))
    # what Stripe has: the webhook reads the subscription from Stripe, not from the event (#853)
    * def stripeSub = karate.fromString(updated).data.object
    * call read('helpers/stripe-has.feature') { id: '#(stripeSub.id)', sub: '#(stripeSub)' }
    Given path '/stripe/webhook'
    And header Stripe-Signature = sign(webhookSecret, updated)
    And request updated
    When method POST
    Then status 200

    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match response.subscription.seats == 3
    And match licensedOf(response)[secondEmail] == true

    # 5. seats removed at the renewal: the last one to join loses the seat, the team is not over the limit
    * def reduced = karate.toString(subscriptionEvent('customer.subscription.updated', 'evt_crew_reduced_' + run, customerId, 2, 1700000200))
    # what Stripe has: the webhook reads the subscription from Stripe, not from the event (#853)
    * def stripeSub = karate.fromString(reduced).data.object
    * call read('helpers/stripe-has.feature') { id: '#(stripeSub.id)', sub: '#(stripeSub)' }
    Given path '/stripe/webhook'
    And header Stripe-Signature = sign(webhookSecret, reduced)
    And request reduced
    When method POST
    Then status 200

    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match response.subscription.seats == 2
    And match response.subscription.over_limit_since == '#notpresent'
    And match licensedOf(response)[ownerEmail] == true
    And match licensedOf(response)[firstEmail] == true
    And match licensedOf(response)[secondEmail] == false

    # 6. a member removed frees the seat for the one without
    Given path '/auth/remove-member'
    And header Authorization = 'Bearer ' + owner.jwt
    And request { "email": "#(firstEmail)" }
    When method DELETE
    Then status 200

    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match licensedOf(response)[secondEmail] == true

    # cleanup
    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method DELETE
    Then status 204

Scenario: on a plan without auto-license nobody gets a seat by joining
    * def run = java.util.UUID.randomUUID().toString().substring(0, 8)
    * def ownerEmail = 'plain-owner-' + run + '@example.com'
    * def memberEmail = 'plain-member-' + run + '@example.com'

    * def owner = call read('helpers/register-verified.feature') { email: '#(ownerEmail)', teamName: 'Plain Team' }
    * def member = call read('helpers/register-verified.feature') { email: '#(memberEmail)', teamName: 'Member Own Team' }
    * def teamId = typeof owner.teamId == 'string' ? owner.teamId : owner.teamId['$oid']

    * call read('helpers/invite-accept.feature') { ownerJwt: '#(owner.jwt)', inviteeJwt: '#(member.jwt)', email: '#(memberEmail)' }

    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match licensedOf(response)[ownerEmail] == false
    And match licensedOf(response)[memberEmail] == false

    Given path '/teams/' + teamId
    And header Authorization = adminAuth
    When method DELETE
    Then status 204
