@requires-graalvm
Feature: JavaScript plugins found in the plugins directory at startup are deployed (#868)

    The other features copy their JavaScript plugins into a RESTHeart that is already running.
    A plugin that is there when RESTHeart starts takes another path: the deployer plugs it while
    the plugins are initialized, before the HTTP server starts. core/build.xml copies this one
    before starting RESTHeart.

Background:
    * url 'http://localhost:8080'

Scenario: a service in the plugins directory before the start answers
    Given path '/deployed-at-startup'
    When method GET
    Then status 200
    And match response == 'here from the start'
