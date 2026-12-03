@ignore
Feature: helper — what Stripe "has": sets a subscription in the stand-in fakeStripe (#853)

# Args: { id: 'sub_x', sub: { customer, status, created, items, trial_end, ... } }
# The webhook reads a customer's subscriptions from here at each event, as it does from Stripe.

Scenario:
    Given url 'http://localhost:8080'
    And path '/test-stripe/subscriptions/' + id
    And request sub
    When method PUT
    Then status 200
