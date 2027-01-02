# A document id that is not valid for the requested id_type is a bad request, not a server error.

@invalid-document-id
Feature: 400 for a document id that is not valid for its id_type

  Background:
    * url baseUrl
    * def authHeader = adminAuth
    * def db = '/test-invalid-document-id'
    * def coll = db + '/coll'

  Scenario: setup
    * header Authorization = authHeader
    Given path db
    And request { }
    When method PUT
    Then assert responseStatus == 201 || responseStatus == 200

    * header Authorization = authHeader
    Given path coll
    And request { }
    When method PUT
    Then assert responseStatus == 201 || responseStatus == 200

  Scenario Outline: GET with id_type=<type> and id '<id>' answers 400
    * header Authorization = authHeader
    Given path coll, '<id>'
    And param id_type = '<type>'
    When method GET
    Then status 400
    And match response.message contains 'wrong document id format: not a valid <type>'

    Examples:
      | type    | id      |
      | OID     | invalid |
      | NUMBER  | invalid |
      | NUMBER  | true    |
      | DATE    | invalid |
      | DATE    | true    |
      | BOOLEAN | invalid |

  Scenario Outline: PUT, PATCH and DELETE with id_type=<type> and an invalid id answer 400
    * header Authorization = authHeader
    Given path coll, 'invalid'
    And param id_type = '<type>'
    And request { "a": 1 }
    When method PUT
    Then status 400

    * header Authorization = authHeader
    Given path coll, 'invalid'
    And param id_type = '<type>'
    And request { "a": 1 }
    When method PATCH
    Then status 400

    * header Authorization = authHeader
    Given path coll, 'invalid'
    And param id_type = '<type>'
    When method DELETE
    Then status 400

    Examples:
      | type    |
      | OID     |
      | NUMBER  |
      | DATE    |
      | BOOLEAN |

  Scenario Outline: a valid id of id_type=<type> is accepted
    * header Authorization = authHeader
    Given path coll, '<id>'
    And param id_type = '<type>'
    When method GET
    Then status 404

    Examples:
      | type    | id                       |
      | OID     | 54c965cbc2e64568e235b711 |
      | NUMBER  | 100                      |
      | DATE    | 100                      |
      | BOOLEAN | _true                    |
