Feature: POST /stripe/webhook — the subscription state is read from Stripe at each event (#853)

# An event says that something changed for a customer. What changed is read from Stripe: here from
# the stand-in fakeStripe (test-plugins), where each scenario first says what Stripe "has" and then
# delivers events, in any order and more than once. The payload of an event gives the customer only.

Background:
    * url 'http://localhost:8080'
    * def adminAuth = 'Basic ' + java.util.Base64.getEncoder().encodeToString('admin:secret'.getBytes())

    # a subscription as Stripe returns it
    * def stripeSub =
    """
    function(customer, status, price, quantity, created, trialEnd) {
      return {
        object: 'subscription', customer: customer, status: status, created: created,
        cancel_at_period_end: false, trial_end: trialEnd || null,
        // nothing here reads these: Stripe always sends them, and in a native image each nested
        // object needs its class in the reachability metadata
        automatic_tax: { enabled: true, disabled_reason: null, liability: { type: 'self' } },
        billing_mode: { type: 'classic' }, cancellation_details: { comment: null, feedback: null, reason: null },
        invoice_settings: { account_tax_ids: null, issuer: { type: 'self' } },
        payment_settings: { payment_method_options: null, payment_method_types: null, save_default_payment_method: 'off' },
        trial_settings: { end_behavior: { missing_payment_method: 'create_invoice' } },
        items: { object: 'list', has_more: false, total_count: 1, url: '/v1/subscription_items', data: [ {
          id: 'si_' + customer, object: 'subscription_item', quantity: quantity,
          current_period_end: 1702592400,
          plan: { id: price, object: 'plan', active: true, amount: 1000, currency: 'eur', interval: 'month', interval_count: 1 },
          price: { id: price, object: 'price', active: true, currency: 'eur', type: 'recurring', unit_amount: 1000,
            recurring: { interval: 'month', interval_count: 1, usage_type: 'licensed' } }
        } ] }
      };
    }
    """
    # the object of an invoice event of a subscription
    * def invoiceOf =
    """
    function(customer, subscription, amountPaid) {
      return {
        id: 'in_' + subscription, object: 'invoice', customer: customer, amount_paid: amountPaid, status: 'paid',
        automatic_tax: { enabled: true, liability: { type: 'self' }, status: 'complete' }, issuer: { type: 'self' },
        status_transitions: { finalized_at: 1700000000, marked_uncollectible_at: null, paid_at: 1700000000, voided_at: null },
        parent: { type: 'subscription_details', subscription_details: { subscription: subscription } }
      };
    }
    """
    * def storedTeam =
    """
    function(teamId) {
      return karate.call('classpath:karate/stripe/helpers/get-team.feature', { teamId: teamId }).response;
    }
    """

    Given path '/restheart-test'
    And header Authorization = adminAuth
    When method PUT
    * match [200, 201] contains responseStatus

    Given path '/teams'
    And header Authorization = adminAuth
    When method PUT
    * match [200, 201] contains responseStatus

Scenario: a trial stays a trial, whichever of its events is delivered last
    # The incident of 2026-12-03. A trial starts with an invoice of zero, paid, while the subscription
    # is trialing; Stripe emits invoice.payment_succeeded and customer.subscription.created in the
    # same second, in any order. The invoice must not make the subscription active.
    * def teamId = '507f191e810c19729de86101'
    * def customerId = 'cus_test_trial_order_1'
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: { stripe_customer_id: '#(customerId)', members: [ { userId: 'u1', role: 'owner', licensed: true } ] } }

    * def trialing = stripeSub(customerId, 'trialing', 'price_test_gold_monthly', 1, 1700000000, 1702592000)
    * call read('helpers/stripe-has.feature') { id: 'sub_trial_order_1', sub: '#(trialing)' }

    # the subscription's event first, the invoice's last: same second
    * def r1 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.created', object: '#(trialing)', eventCreated: 1700000000 }
    * match r1.delivered == 200
    * def r2 = call read('helpers/deliver-event.feature') { type: 'invoice.payment_succeeded', object: '#(invoiceOf(customerId, "sub_trial_order_1", 0))', eventCreated: 1700000000 }
    * match r2.delivered == 200

    * def team = storedTeam(teamId)
    * match team.subscription.status == 'trialing'
    * match team.subscription.plan == 'gold'
    * match team.subscription.trial_end == '#present'
    * match team.subscription.last_applied_event_at == '#notpresent'

    # and the other way round, on a second team
    * def teamId2 = '507f191e810c19729de86102'
    * def customerId2 = 'cus_test_trial_order_2'
    * call read('helpers/put-team.feature') { teamId: '#(teamId2)', team: { stripe_customer_id: '#(customerId2)', members: [ { userId: 'u1', role: 'owner', licensed: true } ] } }
    * def trialing2 = stripeSub(customerId2, 'trialing', 'price_test_gold_monthly', 1, 1700000000, 1702592000)
    * call read('helpers/stripe-has.feature') { id: 'sub_trial_order_2', sub: '#(trialing2)' }

    * def r3 = call read('helpers/deliver-event.feature') { type: 'invoice.payment_succeeded', object: '#(invoiceOf(customerId2, "sub_trial_order_2", 0))', eventCreated: 1700000000 }
    * match r3.delivered == 200
    * def r4 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.created', object: '#(trialing2)', eventCreated: 1700000000 }
    * match r4.delivered == 200
    * match storedTeam(teamId2).subscription.status == 'trialing'

Scenario: an old event delivered late changes nothing: the state is Stripe's, not the event's
    # Stripe has 3 seats. The event of the earlier change to 2 seats arrives after the one to 3,
    # with a payload that still says 2 and a timestamp of the same second.
    * def teamId = '507f191e810c19729de86103'
    * def customerId = 'cus_test_late_event_1'
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: { stripe_customer_id: '#(customerId)', members: [ { userId: 'u1', role: 'owner', licensed: true } ] } }

    * call read('helpers/stripe-has.feature') { id: 'sub_late_1', sub: '#(stripeSub(customerId, "active", "price_test_team_monthly", 3, 1700000000))' }

    * def r1 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.updated', object: '#(stripeSub(customerId, "active", "price_test_team_monthly", 3, 1700000000))', eventCreated: 1700000500 }
    * match r1.delivered == 200
    * def stale = stripeSub(customerId, 'active', 'price_test_team_monthly', 2, 1700000000)
    * def r2 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.updated', object: '#(stale)', eventCreated: 1700000500 }
    * match r2.delivered == 200

    * def team = storedTeam(teamId)
    * match team.subscription.seats == 3
    * match team.subscription.plan == 'team'

Scenario: the end of an old subscription does not send back to the default plan an entity that has a new one
    # The customer canceled one subscription and started another. customer.subscription.deleted of
    # the old one is delivered after the new one was stored.
    * def teamId = '507f191e810c19729de86104'
    * def customerId = 'cus_test_two_subs_1'
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: { stripe_customer_id: '#(customerId)', members: [ { userId: 'u1', role: 'owner', licensed: true } ] } }

    * def old = stripeSub(customerId, 'canceled', 'price_test_gold_monthly', 1, 1700000000)
    * def current = stripeSub(customerId, 'active', 'price_test_gold_annual', 1, 1700005000)
    * call read('helpers/stripe-has.feature') { id: 'sub_two_old', sub: '#(old)' }
    * call read('helpers/stripe-has.feature') { id: 'sub_two_new', sub: '#(current)' }

    * def r1 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.created', object: '#(current)' }
    * match r1.delivered == 200
    * def r2 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.deleted', object: '#(old)' }
    * match r2.delivered == 200

    * def team = storedTeam(teamId)
    * match team.subscription.status == 'active'
    * match team.subscription.stripe_subscription_id == 'sub_two_new'
    * match team.subscription.price_id == 'price_test_gold_annual'

Scenario: when the subscription ends the entity goes back to the default plan, and a late update does not bring it back
    * def teamId = '507f191e810c19729de86105'
    * def customerId = 'cus_test_ended_1'
    * def team = { stripe_customer_id: '#(customerId)', subscription: { plan: 'gold', price_id: 'price_test_gold_monthly', status: 'active', stripe_subscription_id: 'sub_ended_1', seats: 1, cancel_at_period_end: false }, members: [ { userId: 'u1', role: 'owner', licensed: true } ] }
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: '#(team)' }

    * def ended = stripeSub(customerId, 'canceled', 'price_test_gold_monthly', 1, 1700000000)
    * call read('helpers/stripe-has.feature') { id: 'sub_ended_1', sub: '#(ended)' }

    * def r1 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.deleted', object: '#(ended)' }
    * match r1.delivered == 200
    # an update from before the end, redelivered: its payload still says active
    * def r2 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.updated', object: '#(stripeSub(customerId, "active", "price_test_gold_monthly", 1, 1700000000))' }
    * match r2.delivered == 200

    * def stored = storedTeam(teamId)
    * match stored.subscription.plan == 'free'
    * match stored.subscription.status == 'canceled'
    * match stored.subscription.stripe_subscription_id == null

Scenario: an unrecognised price id keeps the previous plan instead of falling back to the default
    * def teamId = '507f191e810c19729de860eb'
    * def customerId = 'cus_test_plan_attr_1'
    * def team = { stripe_customer_id: '#(customerId)', subscription: { plan: 'gold', price_id: 'price_test_gold_monthly', status: 'active', stripe_subscription_id: 'sub_prior', seats: 1, cancel_at_period_end: false }, members: [ { userId: 'u1', role: 'owner', licensed: true } ] }
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: '#(team)' }

    * def other = stripeSub(customerId, 'active', 'price_totally_unrecognised', 1, 1700000000)
    * call read('helpers/stripe-has.feature') { id: 'sub_prior', sub: '#(other)' }
    * def r = call read('helpers/deliver-event.feature') { type: 'customer.subscription.updated', object: '#(other)' }
    * match r.delivered == 200

    * def stored = storedTeam(teamId)
    # plan must stay 'gold' — an unrecognised price must never fall back to the default plan
    * match stored.subscription.plan == 'gold'
    * match stored.subscription.price_id == 'price_totally_unrecognised'

Scenario: customer.subscription.created links a brand new subscription to its team
    * def teamId = '507f191e810c19729de860ed'
    * def customerId = 'cus_test_created_1'
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: { stripe_customer_id: '#(customerId)', members: [ { userId: 'u1', role: 'owner', licensed: true } ] } }

    * def brandNew = stripeSub(customerId, 'active', 'price_test_gold_monthly', 1, 1700000000)
    * call read('helpers/stripe-has.feature') { id: 'sub_created_1', sub: '#(brandNew)' }
    * def r = call read('helpers/deliver-event.feature') { type: 'customer.subscription.created', object: '#(brandNew)' }
    * match r.delivered == 200

    * def stored = storedTeam(teamId)
    * match stored.subscription.plan == 'gold'
    * match stored.subscription.status == 'active'
    * match stored.subscription.stripe_subscription_id == 'sub_created_1'
    * match stored.subscription.sync_rev == 1

    * match stored.subscription.synced_at == '#present'

    # the same event again: the state is the same, and the write only records that Stripe was read (#857)
    * def again = call read('helpers/deliver-event.feature') { type: 'customer.subscription.created', object: '#(brandNew)' }
    * match again.delivered == 200
    * def after = storedTeam(teamId)
    * match after.subscription.sync_rev == 2
    * match after.subscription.status == 'active'
    * match after.subscription.stripe_subscription_id == 'sub_created_1'

Scenario: customer.subscription.trial_will_end records the notice once for a trial end, and keeps it across later syncs
    * def teamId = '507f191e810c19729de860ee'
    * def customerId = 'cus_test_trial_end_1'
    * def team = { stripe_customer_id: '#(customerId)', subscription: { plan: 'gold', price_id: 'price_test_gold_monthly', status: 'trialing', stripe_subscription_id: 'sub_trial_1', seats: 1, cancel_at_period_end: false }, members: [ { userId: 'u1', role: 'owner', licensed: true } ] }
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: '#(team)' }

    * def trialing = stripeSub(customerId, 'trialing', 'price_test_gold_monthly', 1, 1700000000, 1702592000)
    * call read('helpers/stripe-has.feature') { id: 'sub_trial_1', sub: '#(trialing)' }

    * def r1 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.trial_will_end', object: '#(trialing)' }
    * match r1.delivered == 200
    * def first = storedTeam(teamId)
    * match first.subscription.trial_will_end_notified_at == '#present'
    * match first.subscription.trial_will_end_notified_for == first.subscription.trial_end

    # delivered again: the record is the first one's
    * def r2 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.trial_will_end', object: '#(trialing)' }
    * match r2.delivered == 200
    * match storedTeam(teamId).subscription.trial_will_end_notified_at == first.subscription.trial_will_end_notified_at

    # a later sync writes the state and leaves the record beside it
    * call read('helpers/stripe-has.feature') { id: 'sub_trial_1', sub: '#(stripeSub(customerId, "trialing", "price_test_gold_monthly", 2, 1700000000, 1702592000))' }
    * def r3 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.updated', object: '#(trialing)' }
    * match r3.delivered == 200
    * def later = storedTeam(teamId)
    * match later.subscription.seats == 2
    * match later.subscription.trial_will_end_notified_at == first.subscription.trial_will_end_notified_at

Scenario: an invoice event takes the status from the subscription Stripe has, not from the invoice
    * def teamId = '507f191e810c19729de860ef'
    * def customerId = 'cus_test_invoice_ok_1'
    * def team = { stripe_customer_id: '#(customerId)', subscription: { plan: 'gold', price_id: 'price_test_gold_monthly', status: 'past_due', stripe_subscription_id: 'sub_invoice_ok_1', seats: 1, cancel_at_period_end: false }, members: [ { userId: 'u1', role: 'owner', licensed: true } ] }
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: '#(team)' }

    # a payment succeeded and Stripe made the subscription active again
    * call read('helpers/stripe-has.feature') { id: 'sub_invoice_ok_1', sub: '#(stripeSub(customerId, "active", "price_test_gold_monthly", 1, 1700000000))' }
    * def r1 = call read('helpers/deliver-event.feature') { type: 'invoice.payment_succeeded', object: '#(invoiceOf(customerId, "sub_invoice_ok_1", 500))' }
    * match r1.delivered == 200
    * match storedTeam(teamId).subscription.status == 'active'

    # a payment failed and Stripe made it past_due
    * call read('helpers/stripe-has.feature') { id: 'sub_invoice_ok_1', sub: '#(stripeSub(customerId, "past_due", "price_test_gold_monthly", 1, 1700000000))' }
    * def r2 = call read('helpers/deliver-event.feature') { type: 'invoice.payment_failed', object: '#(invoiceOf(customerId, "sub_invoice_ok_1", 0))' }
    * match r2.delivered == 200
    * match storedTeam(teamId).subscription.status == 'past_due'

    # a paid invoice with Stripe still past_due (another invoice is open): past_due it stays
    * def r3 = call read('helpers/deliver-event.feature') { type: 'invoice.payment_succeeded', object: '#(invoiceOf(customerId, "sub_invoice_ok_1", 500))' }
    * match r3.delivered == 200
    * match storedTeam(teamId).subscription.status == 'past_due'

Scenario: when Stripe cannot be read the webhook answers 500 and writes nothing, so that Stripe delivers again
    * def teamId = '507f191e810c19729de86106'
    # the stand-in answers 500 for a customer whose id contains stripe_down
    * def customerId = 'cus_test_stripe_down_1'
    * def team = { stripe_customer_id: '#(customerId)', subscription: { plan: 'gold', price_id: 'price_test_gold_monthly', status: 'active', stripe_subscription_id: 'sub_down_1', seats: 1, cancel_at_period_end: false }, members: [ { userId: 'u1', role: 'owner', licensed: true } ] }
    * call read('helpers/put-team.feature') { teamId: '#(teamId)', team: '#(team)' }

    * def r = call read('helpers/deliver-event.feature') { type: 'customer.subscription.updated', object: '#(stripeSub(customerId, "past_due", "price_test_gold_monthly", 1, 1700000000))' }
    * match r.delivered == 500

    * def stored = storedTeam(teamId)
    * match stored.subscription.status == 'active'
    * match stored.subscription.sync_rev == '#notpresent'

Scenario: an event for a customer no entity is linked to is accepted
    * def r1 = call read('helpers/deliver-event.feature') { type: 'customer.subscription.updated', object: '#(stripeSub("cus_test_nobody", "active", "price_test_gold_monthly", 1, 1700000000))' }
    * match r1.delivered == 200
    # the invoice of a one-off payment: its customer is a buyer, not an entity
    * def r2 = call read('helpers/deliver-event.feature') { type: 'invoice.payment_succeeded', object: { id: 'in_oneoff', object: 'invoice', customer: 'cus_test_buyer' } }
    * match r2.delivered == 200

Scenario: product.updated and price.updated are accepted and just invalidate the catalog cache
    * def r1 = call read('helpers/deliver-event.feature') { type: 'product.updated', object: { id: 'prod_test_1', object: 'product' } }
    * match r1.delivered == 200
    * def r2 = call read('helpers/deliver-event.feature') { type: 'price.updated', object: { id: 'price_test_1', object: 'price' } }
    * match r2.delivered == 200
