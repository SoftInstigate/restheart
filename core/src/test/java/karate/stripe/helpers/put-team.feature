@ignore
Feature: helper — a team as the test wants it, replacing the one a previous run left

# Args: { teamId: '<24 hex>', team: { stripe_customer_id, subscription, members, ... } }

Scenario:
    * def adminAuth = 'Basic ' + java.util.Base64.getEncoder().encodeToString('admin:secret'.getBytes())

    Given url 'http://localhost:8080'
    And path '/teams/' + teamId
    And header Authorization = adminAuth
    When method DELETE
    * match [204, 404] contains responseStatus

    # PUT to a document defaults to write-mode 'update' (404 if absent): 'upsert' creates it
    Given path '/teams/' + teamId
    And param wm = 'upsert'
    And header Authorization = adminAuth
    And request team
    When method PUT
    * match [200, 201] contains responseStatus
