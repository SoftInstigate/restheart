Feature: test CORS headers

Background:
* url 'http://localhost:8080'
* def basic =
"""
function(creds) {
  var temp = creds.username + ':' + creds.password;
  var Base64 = Java.type('java.util.Base64');
  var encoded = Base64.getEncoder().encodeToString(temp.toString().getBytes());
  return 'Basic ' + encoded;
}
"""

Scenario: request proxied and secured service with valid credentianls and check CORS
    Given path '/secho'
    And header Origin = 'https://app.example.com'
    And header Authorization = basic ( {username: 'admin', password: 'secret' } )
    When method GET
    Then status 200
    And match responseHeaders contains { Access-Control-Allow-Credentials: [ 'true' ] }
    # the origin of the request, not *: the response allows credentials
    And match responseHeaders contains any  { Access-Control-Allow-Origin: ['https://app.example.com'] }

Scenario: request proxied and secured service with invalid credentianls and check CORS
    Given path '/secho'
    And header Origin = 'https://app.example.com'
    And header Authorization = basic ( {username: 'admin', password: 'wrong!' } )
    When method GET
    Then status 401
    And match responseHeaders contains { Access-Control-Allow-Credentials: [ 'true' ] }
    # the origin of the request, not *: the response allows credentials
    And match responseHeaders contains any  { Access-Control-Allow-Origin: ['https://app.example.com'] }

Scenario: request proxied and secured service with valid credentianls but forbidden and check CORS
    Given path '/secho'
    And header Origin = 'https://app.example.com'
    And header Authorization = basic ( {username: 'noroles', password: 'secret' } )
    When method GET
    Then status 403
    And match responseHeaders contains { Access-Control-Allow-Credentials: [ 'true' ] }
    # the origin of the request, not *: the response allows credentials
    And match responseHeaders contains any  { Access-Control-Allow-Origin: ['https://app.example.com'] }

Scenario: request service and check CORS
    Given path '/echo'
    And header Origin = 'https://app.example.com'
    When method GET
    Then status 200
    And match responseHeaders contains { Access-Control-Allow-Credentials: [ 'true' ] }
    # the origin of the request, not *: the response allows credentials
    And match responseHeaders contains any  { Access-Control-Allow-Origin: ['https://app.example.com'] }

Scenario: a request without Origin, which no browser sends, has no CORS headers
    Given path '/echo'
    When method GET
    Then status 200
    And match responseHeaders !contains { Access-Control-Allow-Origin: '#notnull' }
    And match responseHeaders !contains { Access-Control-Allow-Credentials: '#notnull' }
    And match responseHeaders !contains { Access-Control-Expose-Headers: '#notnull' }
