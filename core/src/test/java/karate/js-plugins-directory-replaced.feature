@requires-graalvm
Feature: The JavaScript plugins of a directory that is deleted or replaced while RESTHeart runs

    Deleting the directory of a plugin undeploys its plugins. Deleting it and copying a new one in its
    place, as a deployment does, leaves the plugins deployed once: the events of the files deleted with
    a directory were lost, so the old plugins stayed and an interceptor ran twice.

Background:
    * url 'http://localhost:8080'
    * def plugins = ['replacedService', 'replacedInterceptorA', 'replacedInterceptorB', 'replacedInterceptorC']
    * def Copy = Java.type('karate.CopyFolderRecursively')
    # each of the three interceptors adds its letter to the response of the service
    * def once = '#regex replaced:(abc|acb|bac|bca|cab|cba)'

Scenario: a directory replaced by one with the same name has its plugins deployed once, and a deleted one has none
    * eval new Copy().replace('test-js-plugins-replaced', plugins)
    Given path '/replaced'
    When method GET
    Then status 200
    And match response == once

    * eval new Copy().replace('test-js-plugins-replaced', plugins)
    Given path '/replaced'
    When method GET
    Then status 200
    And match response == once

    * eval new Copy().replace('test-js-plugins-replaced', plugins)
    Given path '/replaced'
    When method GET
    Then status 200
    And match response == once

    * eval new Copy().remove('test-js-plugins-replaced', plugins)
    # admin:secret, or the answer for a path that no service handles is 401
    * header Authorization = 'Basic YWRtaW46c2VjcmV0'
    Given path '/replaced'
    When method GET
    Then status 404
