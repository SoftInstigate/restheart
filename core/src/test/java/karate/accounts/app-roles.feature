Feature: appRoles, the application roles of a team membership (#833)

  # A membership has one role, owner or member. appRoles are the application's own roles in the
  # team, free names that restheart-accounts stores and does not interpret. An owner sets them with
  # PATCH /auth/member-role; an invitation may carry them. Rules read them as @team.appRoles and
  # @teams.<appRole>.
  #
  # The rules on /restheart-test/app-roles-scoped live in conf-overrides.yml: a POST passes only
  # when in(value='manager', array=@team.appRoles); a GET reads {"team": {"$in": "@teams.manager"}}.
  #
  # Each scenario invites and activates a fresh member of owner-test's team, so that owner-test's
  # own membership, which other features match exactly, is never changed.
  # X-Skip-Email: true is set globally in karate-config.js.

  Background:
    * url baseUrl
    * configure followRedirects = false
    * def setupResult = karate.call('classpath:karate/accounts/helpers/setup-owner.feature')
    * def ownerJwt = setupResult.ownerJwt
    * def memberEmail = 'app-roles-' + java.util.UUID.randomUUID() + '@example.com'
    * def memberOf = function(list){ return karate.filter(list, function(x){ return x.email == memberEmail })[0] }

  # ---------------------------------------------------------------------------
  Scenario: an invitation carries appRoles, and the member has them once activated
  # ---------------------------------------------------------------------------
    Given path '/auth/invite'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#(memberEmail)", "role": "member", "appRoles": ["manager", " reviewer ", "manager"] }
    When method POST
    Then status 201

    Given path '/auth/invitations'
    And header Authorization = 'Bearer ' + ownerJwt
    When method GET
    Then status 200
    And match memberOf(response).appRoles == ['manager', 'reviewer']

    * def tokenResult = karate.call('classpath:karate/accounts/helpers/get-invite-token.feature', { email: memberEmail })

    Given path '/auth/invitation'
    And param email = memberEmail
    And param token = tokenResult.result
    When method GET
    Then status 200
    And match response.appRoles == ['manager', 'reviewer']

    Given path '/auth/activate'
    And param delivery = 'body'
    And request { "email": "#(memberEmail)", "token": "#(tokenResult.result)", "password": "AppRoles1!" }
    When method PATCH
    Then status 200
    * def memberJwt = response.access_token

    Given path '/auth/team/members'
    And header Authorization = 'Bearer ' + ownerJwt
    When method GET
    Then status 200
    And match memberOf(response) contains { role: 'member', appRoles: ['manager', 'reviewer'] }

    Given path '/auth/teams'
    And header Authorization = 'Bearer ' + memberJwt
    When method GET
    Then status 200
    And match response[0] contains { role: 'member', active: true, appRoles: ['manager', 'reviewer'] }

  # ---------------------------------------------------------------------------
  Scenario: an owner sets and removes a member's appRoles; the role stays as it is
  # ---------------------------------------------------------------------------
    * def member = karate.call('classpath:karate/accounts/helpers/setup-app-roles-member.feature', { ownerJwt: ownerJwt, memberEmail: memberEmail })

    Given path '/auth/member-role'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#(memberEmail)", "appRoles": ["billing-contact"] }
    When method PATCH
    Then status 200

    Given path '/auth/team/members'
    And header Authorization = 'Bearer ' + ownerJwt
    When method GET
    Then status 200
    And match memberOf(response) contains { role: 'member', appRoles: ['billing-contact'] }

    # role and appRoles together
    Given path '/auth/member-role'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#(memberEmail)", "role": "owner", "appRoles": ["manager"] }
    When method PATCH
    Then status 200

    Given path '/auth/team/members'
    And header Authorization = 'Bearer ' + ownerJwt
    When method GET
    Then status 200
    And match memberOf(response) contains { role: 'owner', appRoles: ['manager'] }

    # an empty array removes them
    Given path '/auth/member-role'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#(memberEmail)", "appRoles": [] }
    When method PATCH
    Then status 200

    Given path '/auth/team/members'
    And header Authorization = 'Bearer ' + ownerJwt
    When method GET
    Then status 200
    And match memberOf(response) contains { role: 'owner', appRoles: [] }

  # ---------------------------------------------------------------------------
  Scenario: invalid appRoles are refused with 400, and so is a body with neither role nor appRoles
  # ---------------------------------------------------------------------------
    * def member = karate.call('classpath:karate/accounts/helpers/setup-app-roles-member.feature', { ownerJwt: ownerJwt, memberEmail: memberEmail })
    * def invalid = [ "manager", [1], [""], ["project.manager"], ["$manager"], ["_id"], ["owner"], ["member"] ]
    * def calls = karate.map(invalid, function(x){ return { ownerJwt: ownerJwt, body: { email: memberEmail, appRoles: x } } })
    * def results = karate.call('classpath:karate/accounts/helpers/patch-member-role.feature', calls)
    * match each results contains { status: 400 }

    Given path '/auth/member-role'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#(memberEmail)" }
    When method PATCH
    Then status 400

    # an invitation is validated the same way
    Given path '/auth/invite'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#('invalid-' + memberEmail)", "appRoles": ["owner"] }
    When method POST
    Then status 400

  # ---------------------------------------------------------------------------
  Scenario: a member cannot set appRoles
  # ---------------------------------------------------------------------------
    * def member = karate.call('classpath:karate/accounts/helpers/setup-app-roles-member.feature', { ownerJwt: ownerJwt, memberEmail: memberEmail })

    Given path '/auth/member-role'
    And header Authorization = 'Bearer ' + member.memberJwt
    And request { "email": "#(memberEmail)", "appRoles": ["manager"] }
    When method PATCH
    Then status 403

  # ---------------------------------------------------------------------------
  Scenario: @team.appRoles and @teams.manager in rules, seen by the next request with the same token
  # ---------------------------------------------------------------------------
    * def member = karate.call('classpath:karate/accounts/helpers/setup-app-roles-member.feature', { ownerJwt: ownerJwt, memberEmail: memberEmail })
    * def memberJwt = member.memberJwt

    Given path '/auth/teams'
    And header Authorization = 'Bearer ' + memberJwt
    When method GET
    Then status 200
    * def teamId = response[0].id

    # a clean collection, every run. A bulk delete refuses an empty filter with a 400
    Given path '/restheart-test/app-roles-scoped'
    And header Authorization = adminAuth
    When method PUT
    * match [200, 201] contains responseStatus

    Given path '/restheart-test/app-roles-scoped/*'
    And header Authorization = adminAuth
    And param filter = '{"_id": {"$exists": true}}'
    When method DELETE
    Then status 200

    # no appRoles: @team.appRoles is an empty array, the insert is refused
    Given path '/restheart-test/app-roles-scoped'
    And header Authorization = 'Bearer ' + memberJwt
    And request { "title": "not yet a manager" }
    When method POST
    Then status 403

    Given path '/auth/member-role'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#(memberEmail)", "appRoles": ["manager"] }
    When method PATCH
    Then status 200

    # the same token, the next request: the member is a manager now
    Given path '/restheart-test/app-roles-scoped'
    And header Authorization = 'Bearer ' + memberJwt
    And request { "title": "a manager's document" }
    When method POST
    Then status 201

    Given path '/restheart-test/app-roles-scoped'
    And header Authorization = 'Bearer ' + memberJwt
    And param rep = 's'
    When method GET
    Then status 200
    And match response[*].title == ["a manager's document"]
    And match response[0].team == teamId

    # without the application role, the documents of the team are out of reach again
    Given path '/auth/member-role'
    And header Authorization = 'Bearer ' + ownerJwt
    And request { "email": "#(memberEmail)", "appRoles": [] }
    When method PATCH
    Then status 200

    Given path '/restheart-test/app-roles-scoped'
    And header Authorization = 'Bearer ' + memberJwt
    And param rep = 's'
    When method GET
    Then status 200
    And match response == []
