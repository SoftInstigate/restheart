package org.restheart.stripe.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.bson.BsonObjectId;
import org.junit.jupiter.api.Test;
import org.restheart.plugins.stripe.BillingScope;
import org.restheart.plugins.stripe.LicenseGrantResult;
import org.restheart.plugins.stripe.PlanConfig;
import org.restheart.plugins.stripe.SubscriptionOwner;
import org.restheart.plugins.stripe.SubscriptionOwnerProvider;
import org.restheart.plugins.stripe.SubscriptionState;

class AutoLicenseTest {
    private static final SubscriptionOwner TEAM = new SubscriptionOwner(new BsonObjectId(),
            new BillingScope("db", "teams"), "Crew", "owner@example.com", "cus_1");

    private static final Map<String, PlanConfig> PLANS = Map.of(
            "crew", PlanConfig.fromMap(Map.of("seats", Map.of("mode", "per_seat", "auto-license", true))),
            "team", PlanConfig.fromMap(Map.of("seats", Map.of("mode", "per_seat"))));

    private static SubscriptionOwnerProvider providerOn(String plan, int seats) {
        var provider = mock(SubscriptionOwnerProvider.class);
        var state = new SubscriptionState(plan, null, "active", "sub_1", null, null, seats, false, null);
        when(provider.readSubscription(any(), any())).thenReturn(state);
        return provider;
    }

    @Test
    void grantsInJoinOrderUntilTheSeatsRunOut() {
        var provider = providerOn("crew", 2);
        when(provider.unlicensedUserIds(TEAM)).thenReturn(List.of("a", "b", "c", "d"));
        when(provider.grantLicense(TEAM, "a", 2)).thenReturn(LicenseGrantResult.GRANTED);
        when(provider.grantLicense(TEAM, "b", 2)).thenReturn(LicenseGrantResult.GRANTED);
        when(provider.grantLicense(TEAM, "c", 2)).thenReturn(LicenseGrantResult.NO_SEAT_AVAILABLE);

        assertEquals(new AutoLicense.Result(2, 0), AutoLicense.fit(provider, TEAM, PLANS, "free"));
        // no seat for c: d is not tried
        verify(provider, never()).grantLicense(TEAM, "d", 2);
    }

    @Test
    void goesOnPastAMemberLicensedOrGoneMeanwhile() {
        var provider = providerOn("crew", 3);
        when(provider.unlicensedUserIds(TEAM)).thenReturn(List.of("a", "b", "c"));
        when(provider.grantLicense(TEAM, "a", 3)).thenReturn(LicenseGrantResult.ALREADY_LICENSED);
        when(provider.grantLicense(TEAM, "b", 3)).thenReturn(LicenseGrantResult.MEMBER_NOT_FOUND);
        when(provider.grantLicense(TEAM, "c", 3)).thenReturn(LicenseGrantResult.GRANTED);

        assertEquals(new AutoLicense.Result(1, 0), AutoLicense.fit(provider, TEAM, PLANS, "free"));
    }

    @Test
    void revokesTheLastToJoinWhenTheSeatsGoDown() {
        var provider = providerOn("crew", 2);
        when(provider.licensedUserIds(TEAM)).thenReturn(List.of("owner", "a", "b", "c"));

        assertEquals(new AutoLicense.Result(0, 2), AutoLicense.fit(provider, TEAM, PLANS, "free"));
        verify(provider).revokeLicense(TEAM, "c");
        verify(provider).revokeLicense(TEAM, "b");
        verify(provider, never()).revokeLicense(TEAM, "a");
        verify(provider, never()).revokeLicense(TEAM, "owner");
    }

    @Test
    void doesNothingOnAPlanWithoutTheOption() {
        var provider = providerOn("team", 5);

        assertEquals(new AutoLicense.Result(0, 0), AutoLicense.fit(provider, TEAM, PLANS, "free"));
        verify(provider, never()).unlicensedUserIds(any());
        verify(provider, never()).grantLicense(any(), anyString(), any());
        verify(provider, never()).revokeLicense(any(), anyString());
    }

    @Test
    void doesNothingOnAnUnknownPlan() {
        var provider = providerOn("gone", 5);

        assertEquals(new AutoLicense.Result(0, 0), AutoLicense.fit(provider, TEAM, PLANS, "free"));
        verify(provider, never()).unlicensedUserIds(any());
    }
}
