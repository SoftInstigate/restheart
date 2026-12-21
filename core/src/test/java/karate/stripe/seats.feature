Feature: the seats of a per-seat plan, chosen at checkout (#848)

# Only the paths that answer before calling Stripe: the test configuration has a fake secret key.
# The plan 'team' is per_seat with seats.max 5 (conf-overrides.yml). The owner's team is on the
# default 'free' plan, with no Stripe subscription.

Background:
    * url baseUrl
    * def ownerSetup = karate.call('classpath:karate/accounts/helpers/setup-owner.feature')
    * def authHeader = 'Bearer ' + ownerSetup.ownerJwt

Scenario: a quantity that is not an integer is refused
    Given path '/stripe/checkout'
    And header Authorization = authHeader
    And request { plan: 'team', interval: 'month', quantity: 'three' }
    When method POST
    Then status 400

Scenario: a quantity below one is refused, before anything is created on Stripe
    Given path '/stripe/checkout'
    And header Authorization = authHeader
    And request { plan: 'team', interval: 'month', quantity: 0 }
    When method POST
    Then status 400
    And match response.msg contains 'at least'

Scenario: a quantity above the plan's seats.max is refused
    Given path '/stripe/checkout'
    And header Authorization = authHeader
    And request { plan: 'team', interval: 'month', quantity: 6 }
    When method POST
    Then status 400
    And match response.msg contains 'at most 5'
