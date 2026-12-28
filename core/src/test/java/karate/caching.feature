Feature: caching query parameter behavior on collection GET

Background:
* url 'http://localhost:8080'
* def db = '/test-caching'
* def coll = '/test-caching/coll'
* def authHeader = 'Basic YWRtaW46c2VjcmV0'
* def sidFromLocation = function(location) { return location.substring(location.length-36); }

Scenario: Setup test data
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

    * header Authorization = authHeader
    Given path coll
        And request
        """
        [
            { "_id": "1", "k": "a", "v": 1 },
            { "_id": "2", "k": "a", "v": 2 },
            { "_id": "3", "k": "b", "v": 3 },
            { "_id": "4", "k": "b", "v": 4 }
        ]
        """
    When method POST
    Then status 200

Scenario: GET coll with cache returns paginated data without count metadata unless requested
    * header Authorization = authHeader
    Given path coll
    And param cache = ''
    And param page = 1
    And param pagesize = 2
    And param sort_by = '_id'
    When method GET
    Then status 200
    And match response._returned == 2
    And match response._size == '#notpresent'

Scenario: GET coll with cache and count computes exact count and reports strategy
    * header Authorization = authHeader
    Given path coll
    And param cache = ''
    And param count = ''
    And param page = 1
    And param pagesize = 2
    And param sort_by = '_id'
    When method GET
    Then status 200
    And match response._returned == 2
    And match response._size == 4
    And match responseHeaders['X-Count-Strategy'][0] == 'exact'

Scenario: GET coll with cache and count=estimated reports estimated strategy
    * header Authorization = authHeader
    Given path coll
    And param cache = ''
    And param count = 'estimated'
    And param page = 1
    And param pagesize = 2
    And param sort_by = '_id'
    When method GET
    Then status 200
    And match response._returned == 2
    And match response._size == 4
    And match responseHeaders['X-Count-Strategy'][0] == 'estimated'

Scenario: GET coll with cache count=estimated and filter falls back to exact strategy
    * header Authorization = authHeader
    Given path coll
    And param cache = ''
    And param count = 'estimated'
    And param filter = '{"k":"a"}'
    And param page = 1
    And param pagesize = 2
    And param sort_by = '_id'
    When method GET
    Then status 200
    And match response._returned == 2
    And match response._size == 2
    And match responseHeaders['X-Count-Strategy'][0] == 'exact'

Scenario: GET coll with cache returns the same page when the request is repeated, and the pages that follow it
    # the first request fills the cache, the following ones are served from it
    * header Authorization = authHeader
    Given path coll
    And param cache = ''
    And param pagesize = 2
    And param sort = '{"v":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response[*]._id == ['1', '2']

    * header Authorization = authHeader
    Given path coll
    And param cache = ''
    And param pagesize = 2
    And param sort = '{"v":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response[*]._id == ['1', '2']

    * header Authorization = authHeader
    Given path coll
    And param cache = ''
    And param pagesize = 2
    And param page = 2
    And param sort = '{"v":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response[*]._id == ['3', '4']

    * header Authorization = authHeader
    Given path coll
    And param cache = ''
    And param pagesize = 2
    And param page = 3
    And param sort = '{"v":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response == []

Scenario: GET coll with cache returns the documents beyond those that were cached
    # 1005 documents: the cache holds the first 1000 (get-collection-cache-docs)
    * def docs = karate.map(karate.range(0, 1004), function(i){ return { n: i } })
    * header Authorization = authHeader
    Given path db + '/many'
    And request { }
    When method PUT
    Then assert responseStatus == 201 || responseStatus == 200

    * header Authorization = authHeader
    Given path db + '/many'
    And request docs
    When method POST
    Then status 200

    * header Authorization = authHeader
    Given path db + '/many'
    And param cache = ''
    And param pagesize = 5
    And param sort = '{"n":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response[*].n == [0, 1, 2, 3, 4]

    * header Authorization = authHeader
    Given path db + '/many'
    And param cache = ''
    And param pagesize = 5
    And param sort = '{"n":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response[*].n == [0, 1, 2, 3, 4]

    # the last page of the cached documents
    * header Authorization = authHeader
    Given path db + '/many'
    And param cache = ''
    And param pagesize = 5
    And param page = 200
    And param sort = '{"n":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response[*].n == [995, 996, 997, 998, 999]

    # beyond them: read from the database
    * header Authorization = authHeader
    Given path db + '/many'
    And param cache = ''
    And param pagesize = 5
    And param page = 201
    And param sort = '{"n":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response[*].n == [1000, 1001, 1002, 1003, 1004]

    * header Authorization = authHeader
    Given path db + '/many'
    And param cache = ''
    And param pagesize = 5
    And param page = 202
    And param sort = '{"n":1}'
    And param rep = 's'
    When method GET
    Then status 200
    And match response == []

Scenario: Cleanup
    * header Authorization = authHeader
    Given path db
    When method GET
    Then status 200
    * def etag = responseHeaders['ETag'][0]

    * headers { Authorization: '#(authHeader)', 'If-Match': '#(etag)' }
    Given path db
    When method DELETE
    Then status 204