Feature: the OAuth login records the user's language (#834)

  # GET /auth/oauth/authorize/{provider} is a navigation of the browser, so it carries the
  # browser's Accept-Language. The language of the login is ?locale when given, else the first
  # language of that header; the callback writes it as `locale` on a user who has none.
  #
  # Uses TestOAuthProvider: the authorization URL carries the state, and the callback accepts any
  # code of the form "test-<email>".

  Background:
    * url baseUrl
    * configure followRedirects = false
    * def email = 'oauth-locale-' + java.util.UUID.randomUUID() + '@example.com'
    * def stateOf = function(headers){ return headers['Location'][0].split('state=')[1].split('&')[0] }

  # ---------------------------------------------------------------------------
  Scenario: a new user gets the language of the browser
  # ---------------------------------------------------------------------------
    Given path '/auth/oauth/authorize/test'
    And header Accept-Language = 'it-IT,it;q=0.9,en;q=0.8'
    When method GET
    Then status 307
    * def state = stateOf(responseHeaders)

    Given path '/auth/oauth/callback/test'
    And param code = 'test-' + email
    And param state = state
    When method GET
    Then status 307

    Given path '/users/' + email
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match response.locale == 'it'

  # ---------------------------------------------------------------------------
  Scenario: ?locale wins over the browser
  # ---------------------------------------------------------------------------
    Given path '/auth/oauth/authorize/test'
    And param locale = 'FR'
    And header Accept-Language = 'it-IT,it;q=0.9'
    When method GET
    Then status 307
    * def state = stateOf(responseHeaders)

    Given path '/auth/oauth/callback/test'
    And param code = 'test-' + email
    And param state = state
    When method GET
    Then status 307

    Given path '/users/' + email
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match response.locale == 'fr'

  # ---------------------------------------------------------------------------
  Scenario: a user who has a language keeps it
  # ---------------------------------------------------------------------------
    Given path '/auth/register'
    And request { "firstName": "Locale", "lastName": "Kept", "teamName": "Locale Team", "email": "#(email)", "password": "LocaleKept1!", "locale": "de" }
    When method POST
    Then status 201

    Given path '/auth/oauth/authorize/test'
    And header Accept-Language = 'it-IT,it;q=0.9'
    When method GET
    Then status 307
    * def state = stateOf(responseHeaders)

    Given path '/auth/oauth/callback/test'
    And param code = 'test-' + email
    And param state = state
    When method GET
    Then status 307

    Given path '/users/' + email
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match response.locale == 'de'

  # ---------------------------------------------------------------------------
  Scenario: without ?locale and Accept-Language the user gets no language
  # ---------------------------------------------------------------------------
    Given path '/auth/oauth/authorize/test'
    When method GET
    Then status 307
    * def state = stateOf(responseHeaders)

    Given path '/auth/oauth/callback/test'
    And param code = 'test-' + email
    And param state = state
    When method GET
    Then status 307

    Given path '/users/' + email
    And header Authorization = adminAuth
    When method GET
    Then status 200
    And match response.locale == '#notpresent'

  # ---------------------------------------------------------------------------
  Scenario: a ?locale that is not a language code ends the flow at the error URL
  # ---------------------------------------------------------------------------
    Given path '/auth/oauth/authorize/test'
    And param locale = 'it-IT'
    When method GET
    Then status 307
    And match responseHeaders['Location'][0] contains 'reason='
    And match responseHeaders['Location'][0] !contains 'state='
